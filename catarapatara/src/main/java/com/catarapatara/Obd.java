package com.catarapatara;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Locale;
import java.util.UUID;

/**
 * Reads engine rpm, accelerator pedal and speed from an ELM327 OBD-II adapter (Wi-Fi or
 * Bluetooth) — read-only, standard mode 01 requests only, nothing is ever written to the car.
 *
 * PSA mode: the adapter only listens (silent monitor, no ACK, no requests) to the 125 kbit/s
 * comfort / infotainment CAN behind the head unit and decodes frame 0x0B6 FAST_BSI_DATA
 * (engine rpm, vehicle speed, fuel counter). Frame layout from PSA-RE
 * (github.com/prototux/PSA-RE, Apache-2.0): buses/AEE2010.full/LS.INFO-DIV/0B6.yml.
 */
public final class Obd {
    public interface Listener {
        void onRpm(float rpm);
        void onPedal(float pedal01);
        void onSpeed(float kmh);
        void onStatus(String text, boolean ok);
        /** Any other live value (key → value in display units, see SLOW). */
        void onPid(String key, float value);
        /** Stored fault codes ("P0401,P2463"), empty when none. */
        void onDtc(String codes);
    }

    /**
     * Slower values, one per round so rpm stays fast: {pid, key}. Decoded in value(). Only PIDs the
     * engine reports as supported (0100/0120/0140/0160 bitmaps) are asked. Tuned for the DS4 1.6
     * e-HDi (Bosch EDC17, diesel): rail pressure, boost (MAP − baro), EGR, MAF, temperatures.
     */
    static final int[][] SLOW_PIDS = {{0x05}, {0x0B}, {0x23}, {0x10}, {0x04}, {0x0F}, {0x42}, {0x2C}, {0x2D}, {0x2F}, {0x5C},
            {0x46}, {0x33}, {0x1F}, {0x01}, {0x5E}, {0x0E}, {0x11}, {0x06}, {0x07}, {0x31}, {0x21}, {0x30}, {0x7C}, {0xA4}};

    /** Decodes a mode 01 answer to the value in display units; NaN if unknown. key out[0]. */
    static float value(int pid, int[] b, String[] key) {
        switch (pid) {
            case 0x05: key[0] = "cool"; return b[0] - 40;
            // transmission actual gear (SAE J1979 PID A4): byte B high nibble; 0 = neutral / not engaged
            case 0xA4: key[0] = "gearA4"; return (b[0] & 1) != 0 ? (b[1] >> 4) : Float.NaN;
            case 0x0B: key[0] = "map"; return b[0];
            case 0x23: key[0] = "rail"; return ((b[0] << 8) | b[1]) * 10f / 1000f;      // MPa
            case 0x10: key[0] = "maf"; return ((b[0] << 8) | b[1]) / 100f;              // g/s
            case 0x04: key[0] = "load"; return b[0] / 2.55f;
            case 0x0F: key[0] = "iat"; return b[0] - 40;
            case 0x42: { key[0] = "volt"; float cv = ((b[0] << 8) | b[1]) / 1000f; return cv >= 6 && cv <= 18 ? cv : Float.NaN; }
            case 0x2C: key[0] = "egr"; return b[0] / 2.55f;
            case 0x2D: key[0] = "egrErr"; return b[0] / 1.28f - 100f;
            case 0x2F: key[0] = "fuelPct"; return b[0] / 2.55f;
            case 0x5C: key[0] = "oil"; return b[0] - 40;
            case 0x46: key[0] = "amb"; return b[0] - 40;
            case 0x33: key[0] = "baro"; return b[0];
            case 0x1F: key[0] = "run"; return (b[0] << 8) | b[1];                        // s
            case 0x01: key[0] = "dtcN"; return b[0] & 0x7F;                               // (+ MIL below)
            case 0x5E: key[0] = "lph"; return ((b[0] << 8) | b[1]) / 20f;
            case 0x0E: key[0] = "timing"; return b[0] / 2f - 64f;
            case 0x11: key[0] = "thr"; return b[0] / 2.55f;
            case 0x06: key[0] = "stft"; return b[0] / 1.28f - 100f;
            case 0x07: key[0] = "ltft"; return b[0] / 1.28f - 100f;
            case 0x31: key[0] = "clrKm"; return (b[0] << 8) | b[1];
            case 0x21: key[0] = "milKm"; return (b[0] << 8) | b[1];
            case 0x30: key[0] = "warm"; return b[0];
            case 0x7C: key[0] = "dpfT"; return ((b[0] << 8) | b[1]) / 10f - 40f;         // DPF temperature
            default: return Float.NaN;
        }
    }

    static int len(int pid) {
        switch (pid) {
            case 0x23: case 0x10: case 0x42: case 0x1F: case 0x5E: case 0x31: case 0x21: case 0x7C: return 2;
            case 0x01: case 0xA4: return 4;
            default: return 1;
        }
    }

    private volatile boolean wantDtc = true;

    /** Ask the stored fault codes again (mode 03) on the next round. */
    public void readDtc() { wantDtc = true; }

    public static final String WIFI = "wifi", BT = "bt";
    /** proto: "std" = OBD-II mode 01 requests, "psa" = passive listen to 0x0B6 on the PSA 125k bus. */
    public static final String STD = "std", PSA = "psa";
    private volatile String proto = STD;
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final Listener l;
    private volatile boolean run;
    private Thread thread;
    private volatile Object socket;

    public Obd(Listener l) { this.l = l; }

    /** Bridge mode: only mode 01 PID 0C (engine rpm) is ever sent to the ECU. */
    public volatile boolean rpmOnly = true;

    /**
     * Engine rpm only: "010C" (read-only, standard OBD-II). Protocol 6 (ISO 15765-4 CAN 11/500,
     * the DS4's) first, else the adapter's automatic search. Reports when the ECU stops answering
     * (ignition off) and carries on by itself when it answers again.
     */
    private void rpmLoop(InputStream in, OutputStream out) throws Exception {
        int[] b = data(cmd(in, out, "010C", 4000), 0x0C, 2);
        if (b == null) {
            cmd(in, out, "ATSP0", 1500);
            b = data(cmd(in, out, "010C", 10000), 0x0C, 2);
        }
        int miss = b == null ? 5 : 0;
        if (b != null) { l.onStatus("ECU bağlı", true); l.onRpm(((b[0] << 8) | b[1]) / 4f); }
        else l.onStatus("ECU yanıt vermiyor (kontak açık mı?)", false);
        while (run) {
            String r = cmd(in, out, "010C1", 800);
            b = data(r, 0x0C, 2);
            if (b != null) {
                if (miss >= 5) l.onStatus("ECU bağlı", true);
                miss = 0;
                l.onRpm(((b[0] << 8) | b[1]) / 4f);
            } else if (++miss == 5) {
                l.onStatus("ECU yanıt vermiyor (kontak açık mı?)", false);
            }
            rawTurn(in, out);
            if (miss >= 5) Thread.sleep(700); // ignition off: ask slowly until it answers again
        }
    }

    /** PIN for in-app pairing of classic adapters (1234 on most ELM327s). */
    public volatile String pin = "1234";
    /** What the adapter said to ATZ, its Bluetooth name, and the profile chosen from them. */
    public volatile String adapterId = "", deviceName = "";
    public volatile AdapterProfile profile = AdapterProfile.GENERIC;
    private volatile boolean carOff;
    private volatile long lastEcuAt;
    private int offRuns;
    static final long CAR_OFF_MS = 120000;
    private Exception lastErr;

    private static String name(BluetoothDevice d) {
        String n = d.getName();
        return n == null || n.isEmpty() ? d.getAddress() : n;
    }

    /** Four ways to open the serial port; null if none worked. */
    private Object[] classic(BluetoothDevice dev) {
        for (int k = 0; k < 4 && run; k++) {
            try {
                BluetoothSocket s = k == 0 ? dev.createInsecureRfcommSocketToServiceRecord(SPP)
                        : k == 1 ? dev.createRfcommSocketToServiceRecord(SPP)
                        : (BluetoothSocket) dev.getClass().getMethod(k == 2 ? "createInsecureRfcommSocket" : "createRfcommSocket", int.class).invoke(dev, 1);
                socket = s;
                s.connect();
                return new Object[]{s.getInputStream(), s.getOutputStream()};
            } catch (Exception e) {
                lastErr = e;
                close();
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            }
        }
        return null;
    }

    /** Pairs from inside the app and answers the PIN request itself. */
    @SuppressLint("MissingPermission")
    private boolean bond(final BluetoothDevice dev) {
        final Object lock = new Object();
        final int[] state = {dev.getBondState()};
        android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context c, android.content.Intent i) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null || !d.getAddress().equals(dev.getAddress())) return;
                if (BluetoothDevice.ACTION_PAIRING_REQUEST.equals(i.getAction())) {
                    int v = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1);
                    try {
                        if (v == BluetoothDevice.PAIRING_VARIANT_PIN || v == 5 /* PIN_16_DIGITS */) d.setPin(pin.getBytes());
                        else d.setPairingConfirmation(true);
                        abortBroadcast();
                    } catch (Throwable ignored) {
                    }
                } else {
                    synchronized (lock) { state[0] = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1); lock.notifyAll(); }
                }
            }
        };
        android.content.IntentFilter f = new android.content.IntentFilter(BluetoothDevice.ACTION_PAIRING_REQUEST);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.setPriority(android.content.IntentFilter.SYSTEM_HIGH_PRIORITY - 1);
        try {
            ctx.registerReceiver(r, f);
            if (!dev.createBond()) return dev.getBondState() == BluetoothDevice.BOND_BONDED;
            long end = System.currentTimeMillis() + 20000;
            synchronized (lock) {
                while (run && System.currentTimeMillis() < end && state[0] != BluetoothDevice.BOND_BONDED
                        && !(state[0] == BluetoothDevice.BOND_NONE && System.currentTimeMillis() > end - 19000)) lock.wait(500);
            }
            return dev.getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (Throwable t) {
            return false;
        } finally {
            try { ctx.unregisterReceiver(r); } catch (Throwable ignored) { }
        }
    }

    /** Scans for a BLE ELM327 whose name matches (or any known adapter name). */
    @SuppressLint("MissingPermission")
    private static BluetoothDevice bleScan(BluetoothAdapter a, final String want, long ms) {
        final BluetoothDevice[] found = new BluetoothDevice[1];
        final Object lock = new Object();
        android.bluetooth.le.BluetoothLeScanner sc = a.getBluetoothLeScanner();
        if (sc == null) return null;
        android.bluetooth.le.ScanCallback cb = new android.bluetooth.le.ScanCallback() {
            @Override public void onScanResult(int type, android.bluetooth.le.ScanResult r) {
                BluetoothDevice d = r.getDevice();
                String n = d.getName();
                if (n == null && r.getScanRecord() != null) n = r.getScanRecord().getDeviceName();
                if (n == null) return;
                String low = n.toLowerCase(Locale.ROOT);
                if (want != null ? low.contains(want) : looksLikeAdapter(low)) {
                    synchronized (lock) { if (found[0] == null) { found[0] = d; lock.notifyAll(); } }
                }
            }
        };
        try {
            sc.startScan(cb);
            synchronized (lock) { if (found[0] == null) lock.wait(ms); }
        } catch (Throwable ignored) {
        } finally {
            try { sc.stopScan(cb); } catch (Throwable ignored) { }
        }
        return found[0];
    }

    /** For BLE adapters (GATT needs a context). */
    public static volatile android.content.Context ctx;

    /** mode: "wifi" (host:port, default 192.168.0.10:35000) or "bt" (paired device name contains target, default OBD/ELM/Vlink). */
    public synchronized void start(final String mode, final String target, String proto) {
        stop();
        this.proto = PSA.equals(proto) ? PSA : STD;
        run = true;
        thread = new Thread(new Runnable() {
            public void run() {
                while (run) {
                    try {
                        session(mode, target);
                    } catch (Exception e) {
                        l.onStatus("OBD: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), false);
                    }
                    close();
                    if (carOff) { offRuns++; sleep(offRuns < 20 ? 30000 : 120000); }   // car off: let the adapter sleep
                    else sleep(4000);                                                     // dropped while driving: retry fast
                }
            }
        }, "obd");
        thread.start();
    }

    public synchronized void stop() {
        run = false;
        close();
        if (thread != null) thread.interrupt();
        thread = null;
    }

    @SuppressLint("MissingPermission")
    static final String[] NAMES = {"obd", "elm", "vlink", "v-link", "vgate", "icar", "konnwei", "kw9", "viecar", "obdlink", "carista", "veepeak", "scan", "vehiconn", "obdii", "obd2"};

    static boolean looksLikeAdapter(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        for (String k : NAMES) if (n.contains(k)) return true;
        return false;
    }

    /** A paired Bluetooth OBD adapter, or null. */
    public static BluetoothDevice pairedAdapter() {
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null || !a.isEnabled()) return null;
            for (BluetoothDevice d : a.getBondedDevices()) if (looksLikeAdapter(d.getName())) return d;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void session(String mode, String target) throws Exception {
        InputStream in;
        OutputStream out;
        if (BT.equals(mode)) {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null) throw new Exception("Bluetooth yok");
            BluetoothDevice dev = null;
            boolean forceLe = false;
            String want = target == null || target.isEmpty() ? null : target.toLowerCase(Locale.ROOT);
            // A picked device by address ("AA:BB:CC:DD:EE:FF" or "…|le"): no pairing needed for it to be found.
            if (want != null && want.matches("^([0-9a-f]{2}:){5}[0-9a-f]{2}(\\|le)?$")) {
                forceLe = want.endsWith("|le");
                dev = a.getRemoteDevice(want.substring(0, 17).toUpperCase(Locale.ROOT));
                want = null;
                // Vgate "Android-Vlink" is dual-mode: its classic serial side is the steady one (the BLE
                // side, meant for iPhones, kept dropping on 04.12), so ignore a BLE pick for it.
                String dn = name(dev).toLowerCase(Locale.ROOT);
                if (forceLe && dn.contains("vlink") && !AdapterProfile.iphoneOnly(name(dev))) forceLe = false;
            }
            if (dev == null) for (BluetoothDevice d : a.getBondedDevices()) {
                String n = d.getName() == null ? "" : d.getName().toLowerCase(Locale.ROOT);
                if (want != null ? n.contains(want) : looksLikeAdapter(n)) { dev = d; break; }
            }
            // BLE adapters (VehiConn…) need no pairing: look for one nearby.
            if (dev == null && ctx != null) {
                l.onStatus("OBD: BLE adaptör aranıyor…", false);
                dev = bleScan(a, want, 8000);
            }
            if (dev == null) throw new Exception("OBD adaptörü bulunamadı (eşleşmiş ya da yakında BLE yok)");
            deviceName = name(dev);
            l.onStatus("OBD: " + name(dev) + " bağlanıyor…", false);
            a.cancelDiscovery();
            Object[] io = null;
            Exception last = null;
            // Classic serial first (unless it is a BLE-only adapter), the way Car Scanner / AndrOBD do it:
            // insecure SPP works even without pairing on many adapters; if not, pair from inside the
            // app with the PIN (the unit's own Bluetooth app may be unable to), then the fallbacks.
            if (!forceLe && dev.getType() != BluetoothDevice.DEVICE_TYPE_LE) {
                io = classic(dev);
                if (io == null && run && ctx != null && dev.getBondState() != BluetoothDevice.BOND_BONDED) {
                    l.onStatus("OBD: " + name(dev) + " eşleştiriliyor (" + pin + ")…", false);
                    if (bond(dev)) io = classic(dev);
                }
                if (io == null) last = lastErr;
            }
            if (io == null && ctx != null && (forceLe || dev.getType() != BluetoothDevice.DEVICE_TYPE_CLASSIC)) {
                l.onStatus("OBD: " + name(dev) + " (BLE) bağlanıyor…", false);
                BleSerial b = new BleSerial();
                socket = b;
                try {
                    b.connect(ctx, dev);
                    io = new Object[]{b.in, b.out};
                } catch (Exception e) {
                    last = e;
                    try { b.close(); } catch (Throwable ignored) { }
                    socket = null;
                    // a dual-mode adapter chosen as BLE: BLE failed, so try its classic serial side too
                    if (forceLe && dev.getType() != BluetoothDevice.DEVICE_TYPE_LE) {
                        l.onStatus("OBD: " + name(dev) + " BLE olmadı, klasik bağlantı deneniyor…", false);
                        io = classic(dev);
                    }
                    if (io == null) throw e;
                }
            }
            if (io == null) {
                // Classic ELM327s take one connection at a time: the usual cause is a phone app (Car Scanner…) holding it.
                String m = last == null || last.getMessage() == null ? "" : last.getMessage().toLowerCase(Locale.ROOT);
                boolean busy = m.contains("read failed") || m.contains("socket") || m.contains("timeout") || m.contains("busy") || m.isEmpty();
                throw new Exception(busy ? "adaptör meşgul: telefondaki OBD uygulamasını (Car Scanner vb.) kapat"
                        : "adaptöre bağlanılamadı: " + last.getMessage());
            }
            in = (InputStream) io[0];
            out = (OutputStream) io[1];
        } else {
            String host = "192.168.0.10";
            int port = 35000;
            if (target != null && !target.trim().isEmpty()) {
                String[] p = target.trim().split(":");
                host = p[0];
                if (p.length > 1) port = Integer.parseInt(p[1]);
            }
            l.onStatus("OBD: " + host + " bağlanıyor…", false);
            Socket s = new Socket();
            socket = s;
            s.connect(new InetSocketAddress(host, port), 5000);
            s.setSoTimeout(3000);
            in = s.getInputStream();
            out = s.getOutputStream();
        }
        if (PSA.equals(proto)) { psaListen(in, out); return; }
        // Stage 1: is it an ELM327 at all? (a phone or headset on the same name answers nothing)
        l.onStatus("OBD: adaptör başlatılıyor…", false);
        String id = cmd(in, out, "ATZ", 2500);
        adapterId = id.replace('\r', ' ').replace('\n', ' ').trim();
        profile = AdapterProfile.detect(deviceName, adapterId);
        l.onStatus("OBD: " + profile.label + " · başlatılıyor…", false);
        if (!id.toUpperCase(Locale.ROOT).contains("ELM") && !id.toUpperCase(Locale.ROOT).contains("OK")) {
            id = cmd(in, out, "ATI", 1500);
            if (!id.toUpperCase(Locale.ROOT).contains("ELM") && id.replaceAll("[^0-9A-Za-z]", "").isEmpty())
                throw new Exception("adaptör yanıt vermiyor (ELM327 mi?)");
        }
        for (String c : new String[]{"ATE0", "ATL0", "ATS0", "ATH0", "ATAT2", "ATSP6"}) {
            cmd(in, out, c, 1500);
        }
        if (rpmOnly) { rpmLoop(in, out); return; }
        // Stage 2: the car. DS4 / C4 B7 (AEE2010): ISO 15765-4 CAN, 11 bit, 500 kbit/s = protocol 6.
        // Else let the adapter search. Until an ECU answers, say so (it used to show "bağlı" here).
        l.onStatus("OBD: adaptör hazır · araç aranıyor…", false);
        String first = cmd(in, out, "0100", 4000);
        if (!first.contains("41")) {
            cmd(in, out, "ATSP0", 1500);
            first = cmd(in, out, "0100", 8000);
        }
        // Stage 3: wait for the ECU (ignition off: the adapter answers, the car does not)
        long waitFrom = System.currentTimeMillis();
        while (!first.contains("41")) {
            if (System.currentTimeMillis() - waitFrom > CAR_OFF_MS) { carOff = true; throw new Exception("araç kapalı · adaptör uykuya bırakıldı"); }
            l.onStatus("OBD: adaptör bağlı · ECU yanıt vermiyor (kontak açık mı?)", false);
            Thread.sleep(3000);
            first = cmd(in, out, "0100", 4000);
        }
        carOff = false;
        offRuns = 0;
        lastEcuAt = System.currentTimeMillis();
        // The DS4 answers broadcast requests from two units: engine (7E8) and gearbox (7E9). The gearbox's short
        // PID list used to win the race, so hararet, MAF, boost… were never asked. Talk to the engine only (7E0);
        // if it stays silent that way, go back to broadcast.
        cmd(in, out, "ATSH7E0", 1000);
        if (!cmd(in, out, "0100", 2000).contains("41")) { cmd(in, out, "ATSH7DF", 1000); obdHeader = "ATSH7DF"; }
        else obdHeader = "ATSH7E0";
        l.onStatus("OBD bağlı", true);
        // Which PIDs does this engine answer? (bitmaps 01-20, 21-40, 41-60, 61-80)
        boolean[] sup = new boolean[0x101];
        for (int base = 0; base <= 0xA0; base += 0x20) {
            long bits = bitmap(cmd(in, out, String.format(Locale.US, "01%02X", base), 1500), base);
            if (bits < 0) break;
            for (int k = 0; k < 32; k++) if ((bits & (1L << (31 - k))) != 0) sup[base + 1 + k] = true;
            if ((bits & 1) == 0) break;
        }
        int[] slow = new int[SLOW_PIDS.length];
        int ns = 0;
        for (int[] sp : SLOW_PIDS) if (sup[sp[0]]) slow[ns++] = sp[0];
        if (ns == 0) for (int[] sp : SLOW_PIDS) slow[ns++] = sp[0]; // no bitmap: try them all, drop the silent ones
        int[] miss = new int[0x101];
        // Fuel for the consumption figures: the ECU's own fuel rate (0x5E) or else air flow (0x10), read every
        // second round instead of waiting its turn among the slow values (that left it 5–10 s old).
        int fuelPid = sup[0x5E] ? 0x5E : sup[0x10] ? 0x10 : 0;
        if (fuelPid != 0) { int k = 0; for (int q = 0; q < ns; q++) if (slow[q] != fuelPid) slow[k++] = slow[q]; ns = k; }
        l.onPid("pids", ns);
        boolean pedalD = true;
        // CAN engines answer several PIDs in one request: rpm + pedal in one round trip instead of two.
        boolean multi = false;
        {
            String t = cmd(in, out, "010C491", 700);
            multi = data(t, 0x0C, 2) != null && after(t, 0x0C, 2, 0x49, 1) != null;
        }
        l.onPid("multi", multi ? 1 : 0);
        PsaDids psa = new PsaDids();
        int n = 0, si = 0;
        long voltAt = 0, dtcAt = 0, retryAt = System.currentTimeMillis();
        String[] key = new String[1];
        while (run) {
            if (multi && pedalD) {
                String r = cmd(in, out, "010C491", 600);
                int[] b = data(r, 0x0C, 2), p = after(r, 0x0C, 2, 0x49, 1);
                if (b != null) { l.onRpm(((b[0] << 8) | b[1]) / 4f); lastEcuAt = System.currentTimeMillis(); }
                if (p != null) l.onPedal(Math.max(0, (p[0] / 2.55f - 14f) / 66f));
                else if (b == null) multi = false;          // the engine stopped answering it: back to one by one
            } else {
            String r = cmd(in, out, "010C1", 600);
            int[] b = data(r, 0x0C, 2);
            if (b != null) { l.onRpm(((b[0] << 8) | b[1]) / 4f); lastEcuAt = System.currentTimeMillis(); }
            }
            // the car was switched off: end the session so the adapter can go to sleep
            if (lastEcuAt > 0 && System.currentTimeMillis() - lastEcuAt > CAR_OFF_MS) { carOff = true; throw new Exception("araç kapandı · adaptör uykuya bırakıldı"); }
            if (!(multi && pedalD) && n % 2 == 0) {
                // Accelerator pedal position D (0x49); falls back to throttle position (0x11).
                int[] p = data(cmd(in, out, pedalD ? "01491" : "01111", 600), pedalD ? 0x49 : 0x11, 1);
                if (p == null && pedalD) pedalD = false;
                else if (p != null) l.onPedal(pedalD ? Math.max(0, (p[0] / 2.55f - 14f) / 66f) : p[0] / 255f);
            }
            if (n % 5 == 0) {
                int[] s = data(cmd(in, out, "010D1", 600), 0x0D, 1);
                if (s != null) l.onSpeed(s[0]);
            }
            if (fuelPid != 0 && n % 2 == 1 && miss[fuelPid] < 3) {
                int[] v = data(cmd(in, out, String.format(Locale.US, "01%02X1", fuelPid), 600), fuelPid, len(fuelPid));
                if (v == null) miss[fuelPid]++;
                else { miss[fuelPid] = 0; float f = value(fuelPid, v, key); if (!Float.isNaN(f)) l.onPid(key[0], f); }
            }
            // one slower value per round
            if (ns > 0 && n % 2 == 1) {
                for (int tries = 0; tries < ns; tries++) {
                    int pid = slow[si % ns];
                    si++;
                    if (miss[pid] >= 3) continue;
                    int ln = len(pid);
                    int[] v = data(cmd(in, out, String.format(Locale.US, "01%02X1", pid), 700), pid, ln);
                    if (v == null) { miss[pid]++; break; }
                    miss[pid] = 0;
                    float f = value(pid, v, key);
                    if (!Float.isNaN(f)) l.onPid(key[0], f);
                    if (pid == 0x01) {
                        l.onPid("mil", (v[0] & 0x80) != 0 ? 1 : 0);
                        // readiness monitors (SAE J1979 PID 01 bytes B-D), kept raw for the diagnostics page
                        if (v.length >= 4) { l.onPid("rdyB", v[1]); l.onPid("rdyC", v[2]); l.onPid("rdyD", v[3]); }
                    }
                    break;
                }
            }
            long now = System.currentTimeMillis();
            // values that were silent (often: engine not running yet when we connected) get another chance each minute
            if (now - retryAt > 60000) {
                retryAt = now;
                for (int k = 0; k < miss.length; k++) if (miss[k] >= 3) miss[k] = 0;
                if (!pedalD) pedalD = true;
                if (!multi) { String t = cmd(in, out, "010C491", 700); multi = data(t, 0x0C, 2) != null && after(t, 0x0C, 2, 0x49, 1) != null; }
            }
            psa.poll(in, out, now);
            if (now - voltAt > 5000) {
                voltAt = now;
                // Only the "12.6V" part counts: a late engine reply in the same buffer ("410C0C3A") used to be
                // glued onto the digits and gave absurd voltages. Plausible range only.
                float bv = volts(cmd(in, out, "ATRV", 600));
                if (!Float.isNaN(bv)) l.onPid("batt", bv);
            }
            rawTurn(in, out);
            if (wantDtc || now - dtcAt > 120000) {
                wantDtc = false;
                dtcAt = now;
                l.onDtc(codes(cmd(in, out, "03", 2500)));
                // pending (07) and permanent (0A) codes: read-only requests
                l.onPid("__pending:" + codes(cmd(in, out, "07", 2500), "47"), 0);
                l.onPid("__permanent:" + codes(cmd(in, out, "0A", 2500), "4A"), 0);
            }
            n++;
        }
    }

    /** Passive PSA listening: user CAN protocol B = 11-bit, 125 kbit/s (500/4), silent, filtered on 0x0B6. */
    private void psaListen(InputStream in, OutputStream out) throws Exception {
        for (String c : new String[]{"ATZ", "ATE0", "ATL0", "ATS0", "ATH1", "ATCAF0", "ATCSM1"}) cmd(in, out, c, c.equals("ATZ") ? 2500 : 1500);
        String r = cmd(in, out, "ATPBC004", 1500);
        if (r.contains("?")) throw new Exception("adaptör PSA dinleme modunu desteklemiyor (ATPB)");
        cmd(in, out, "ATSPB", 1500);
        cmd(in, out, "ATCRA0B6", 1500);
        out.write("ATMA\r".getBytes("US-ASCII"));
        out.flush();
        l.onStatus("PSA CAN dinleniyor…", false);
        StringBuilder line = new StringBuilder();
        long lastFrame = System.currentTimeMillis(), lastT = 0;
        int lastFuel = -1;
        float rate = 0;
        boolean ok = false;
        while (run) {
            if (in.available() <= 0) {
                if (System.currentTimeMillis() - lastFrame > 6000) throw new Exception("PSA CAN: 0x0B6 gelmiyor (kablo / kontak?)");
                Thread.sleep(5);
                continue;
            }
            int ch = in.read();
            if (ch < 0) throw new Exception("bağlantı koptu");
            if (ch == '>') { // monitor stopped (buffer full…): restart it
                out.write("ATMA\r".getBytes("US-ASCII"));
                out.flush();
                line.setLength(0);
                continue;
            }
            if (ch != '\r' && ch != '\n') { line.append((char) ch); continue; }
            String h = line.toString().replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.ROOT);
            line.setLength(0);
            if (!h.startsWith("0B6") || h.length() < 3 + 14) continue;
            int[] b = new int[(h.length() - 3) / 2];
            for (int k = 0; k < b.length; k++) b[k] = Integer.parseInt(h.substring(3 + k * 2, 5 + k * 2), 16);
            long now = System.currentTimeMillis();
            lastFrame = now;
            int rawRpm = (b[0] << 8) | b[1];
            if (rawRpm != 0xFFFF) l.onRpm(rawRpm * 0.125f);
            int rawSpd = (b[2] << 8) | b[3];
            if (rawSpd != 0xFFFF) l.onSpeed(rawSpd * 0.01f);
            // Rolling fuel counter (80 mm3 per bit, wraps at 255) → fuel flow → rough pedal/load.
            int fuel = b[6];
            if (lastFuel >= 0 && lastT > 0 && now > lastT) {
                int d = (fuel - lastFuel + 256) % 256;
                float lh = d * 80e-6f / ((now - lastT) / 3_600_000f);   // litres per hour
                rate += (lh - rate) * 0.3f;
                float rpm = rawRpm * 0.125f, idle = 0.7f, max = Math.max(1.5f, rpm * 0.0045f);
                l.onPedal(Math.max(0, Math.min(1, (rate - idle) / (max - idle))));
            }
            lastFuel = fuel;
            lastT = now;
            if (!ok) { ok = true; l.onStatus("PSA CAN bağlı", true); }
        }
    }

    /** Mode 03 answer → "P0401,P2463" (handles single and multi-frame CAN answers). */
    static String codes(String r) { return codes(r, "43"); }

    static String codes(String r, String head) {
        if (r == null) return "";
        StringBuilder hex = new StringBuilder();
        for (String line : r.split("[\\r\\n]+")) {
            String t = line.trim().toUpperCase(Locale.ROOT);
            if (t.isEmpty() || t.contains("NO DATA") || t.contains("SEARCH")) continue;
            if (t.matches("^[0-9A-F]:.*")) t = t.substring(2);
            else if (t.matches("^[0-9A-F]{3}$")) continue; // multi-frame byte count
            hex.append(t.replaceAll("[^0-9A-F]", ""));
        }
        String h = hex.toString();
        int i = h.indexOf(head);
        if (i < 0) return "";
        h = h.substring(i + 2);
        // CAN (the DS4): the first byte is the number of codes, the rest may be padding.
        int bytes = h.length() / 2, cnt = bytes > 0 ? Integer.parseInt(h.substring(0, 2), 16) : 0;
        if (bytes % 2 == 1 || (cnt > 0 && 1 + 2 * cnt <= bytes)) {
            h = h.substring(2, Math.min(h.length(), 2 + cnt * 4));
        }
        StringBuilder out = new StringBuilder();
        for (int k = 0; k + 4 <= h.length(); k += 4) {
            int a = Integer.parseInt(h.substring(k, k + 2), 16), b = Integer.parseInt(h.substring(k + 2, k + 4), 16);
            if (a == 0 && b == 0) continue;
            String code = "PCBU".charAt((a >> 6) & 3) + Integer.toString((a >> 4) & 3) + Integer.toHexString(a & 15).toUpperCase(Locale.ROOT)
                    + String.format(Locale.US, "%02X", b);
            if (out.length() > 0) out.append(',');
            out.append(code);
        }
        return out.toString();
    }

    /** In a multi-PID answer ("410C1AF8491F"): the bytes of the PID that follows the first one. */
    private static int[] after(String r, int pid, int len, int pid2, int len2) {
        if (r == null) return null;
        String h = r.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.ROOT);
        String key = String.format(Locale.US, "41%02X", pid);
        int i = h.indexOf(key);
        if (i < 0) return null;
        int j = i + 4 + len * 2;
        String k2 = String.format(Locale.US, "%02X", pid2);
        if (h.length() < j + 2 + len2 * 2 || !h.startsWith(k2, j)) return null;
        int[] b = new int[len2];
        for (int q = 0; q < len2; q++) b[q] = Integer.parseInt(h.substring(j + 2 + q * 2, j + 4 + q * 2), 16);
        return b;
    }

    /**
     * Citroën / Peugeot (AEE2010, DS4 / C4 B7) extras read with UDS ReadDataByIdentifier (0x22) on the
     * default session: the body computer (BSI, request 0x752, answer 0x652) knows the litres in the tank,
     * oil level and temperature, battery voltage / charge / temperature, the alternator set point and the
     * car's own range and consumption; the tyre module (0x6AF / 0x68F) the four pressures and temperatures.
     * Addresses and scaling as documented by nico1080 (github.com/nico1080/OBD-LCD-display-for-PSA) for a
     * DS4 with BSI2010. Read-only. One group every few seconds, so rpm stays quick; an identifier the car
     * does not answer three times is dropped.
     */
    private final class PsaDids {
        // {tx, rx, did, length, scale ×1e6, offset, key}
        private final Object[][] BSI = {
                {0x752, 0x652, 0xD8C3, 2, 10000, 0, "psaFuelL"},     // fuel in tank, measured (L)
                {0x752, 0x652, 0xD8E1, 2, 1000000, 0, "psaRange"},   // range (km)
                {0x752, 0x652, 0xDB84, 1, 1000000, 0, "psaOilLvl"},  // oil level measured (%)
                {0x752, 0x652, 0xDB83, 1, 1000000, -40, "psaOilT"},  // oil temperature (°C)
                {0x752, 0x652, 0xDA46, 2, 1000, 0, "psaBatV"},       // battery voltage (V)
                {0x752, 0x652, 0xDA21, 1, 1000000, 0, "psaBatSoc"},  // battery charge (%)
                {0x752, 0x652, 0xDA47, 1, 1000000, -40, "psaBatT"},  // battery temperature (°C)
                {0x752, 0x652, 0xDA45, 1, 100000, 0, "psaAltSet"},   // alternator set point (V)
                {0x752, 0x652, 0xD912, 1, 500000, -40, "psaOutT"},   // outside temperature (°C)
                {0x752, 0x652, 0xD8C7, 2, 100000, 0, "psaInst"},     // car's instant consumption (L/100)
        };
        private final Object[][] TYRES = {
                {0x6AF, 0x68F, 0xD610, 2, 1000, 0, "tyreFL"}, {0x6AF, 0x68F, 0xD60F, 2, 1000, 0, "tyreFR"},
                {0x6AF, 0x68F, 0xD612, 2, 1000, 0, "tyreRL"}, {0x6AF, 0x68F, 0xD611, 2, 1000, 0, "tyreRR"},
                {0x6AF, 0x68F, 0xD60E, 1, 1000000, -50, "tyreTFL"}, {0x6AF, 0x68F, 0xD60D, 1, 1000000, -50, "tyreTFR"},
                {0x6AF, 0x68F, 0xD60C, 1, 1000000, -50, "tyreTRL"}, {0x6AF, 0x68F, 0xD60B, 1, 1000000, -50, "tyreTRR"},
        };
        // automatic gearbox (AM6/AT6, UDS at 6A9/689 per PSA-RE): lever position shown on the cluster (P R N D…)
        // and the gear engaged — the only way to see R and P from the OBD socket
        private final Object[][] GEAR = {
                {0x6A9, 0x689, 0xD500, 1, 1000000, 0, "psaLever"},
                {0x6A9, 0x689, 0xD501, 1, 1000000, 0, "psaGear"},
        };
        // what the cluster shows, from the same body computer (identifiers and scaling: PSA-RE,
        // diag/AEE2010.full/BSI/BSI2010/dids, Apache-2.0). Cruise control / limiter state and set speed and
        // the "a door is open" lamp often; each door, odometer, service and trip slowly.
        private final Object[][] FAST = {
                {0x752, 0x652, 0xD8D2, 1, 1000000, 0, "psaCruiseSt"},   // 0 paused, 1 active, 2 limiting, 3/4 exceeded, 5 n/a, 6 cannot, 7 fault
                {0x752, 0x652, 0xD8FF, 1, 1000000, 0, "psaCruiseRef"},  // set speed km/h (255 = inactive)
                {0x752, 0x652, 0xD8CC, 1, 1000000, 0, "psaLimiterReq"}, // limiter selected
                {0x752, 0x652, 0xDAB5, 1, 1000000, 0, "psaDoorLamp"},   // open-door lamp on the cluster
        };
        private final Object[][] DOORS = {
                {0x752, 0x652, 0xDA96, 1, 1000000, 0, "psaDoorFL"}, {0x752, 0x652, 0xDA94, 1, 1000000, 0, "psaDoorFR"},
                {0x752, 0x652, 0xDA92, 1, 1000000, 0, "psaDoorRL"}, {0x752, 0x652, 0xDA90, 1, 1000000, 0, "psaDoorRR"},
        };
        private final Object[][] SLOW = {
                {0x752, 0x652, 0xDBA2, 4, 1000000, 0, "psaOdo"},        // total km
                {0x752, 0x652, 0xDBED, 2, 1000000, 0, "psaSvcKm"},      // km to next service
                {0x752, 0x652, 0xDBEE, 2, 1000000, 0, "psaSvcDays"},    // days to next service
                {0x752, 0x652, 0xDB9A, 4, 100, 0, "psaTripKm"},         // trip 1 distance (0.0001 km)
                {0x752, 0x652, 0xDB98, 4, 500000, 0, "psaTripS"},       // trip 1 duration (0.5 s)
        };
        private long fastAt, doorAt, slowAt;
        private boolean gearGone;
        private long gearAt;
        private float lastDoorLamp;
        private final java.util.HashMap<Integer, Integer> miss = new java.util.HashMap<>();
        private long bsiAt, tyreAt;
        private int bi;
        private boolean tyresGone;
        // PSA ECUs answer unpadded 4-byte requests (DLC 4, as DiagBox and nico1080's reader send them);
        // some ignore the ELM's padded 8-byte frames. null = not known yet, true = send raw with CAF off.
        private Boolean raw;
        private boolean cafOff;

        private long anyAt;
        private int fi, di, si;

        /**
         * One body-computer question at a time, at most every 0.8 s: the engine's rpm (engine sound) is read in
         * between, so the PSA extras never hold the rpm back for more than one short answer.
         */
        void poll(InputStream in, OutputStream out, long now) throws Exception {
            if (now - anyAt < 800) return;
            // the engine ECU's own records (PSA KWP, read only): turbo and cruise/limiter often, DPF and cooling slowly
            if (now > engOffUntil && now - engAt > 2000) {   // ~0.5 s of adapter time every 2 s: rpm stays quick
                engAt = now;
                String lid;
                if (now - engSlowAt > 15000) { engSlowAt = now; lid = (es++ % 2 == 0) ? "CB" : "CD"; }   // each about every 30 s
                else lid = (ef++ % 2 == 0) ? "CC" : "CA";                                                 // each every 4 s
                engine(in, out, lid);
                anyAt = System.currentTimeMillis();
                return;
            }
            Object[] one = null;
            if (!gearGone && now - gearAt > 1500) {
                gearAt = now;
                read(in, out, GEAR);
                Integer a = miss.get(0xD500), b = miss.get(0xD501);
                if (a != null && a >= 3 && b != null && b >= 3) gearGone = true;   // no UDS gearbox ECU here
                anyAt = System.currentTimeMillis();
                return;
            }
            if (now - fastAt > 2500 / FAST.length) {             // cruise / limiter / door lamp: each about every 2.5 s
                fastAt = now; one = FAST[(fi++) % FAST.length];
            } else if (now - doorAt > (lastDoorLamp > 0 ? 1000 : 5000)) {
                doorAt = now; one = DOORS[(di++) % DOORS.length];
            } else if (now - slowAt > 12000) {
                slowAt = now; one = SLOW[(si++) % SLOW.length];
            } else if (now - bsiAt > 1500) {
                bsiAt = now; one = BSI[(bi++) % BSI.length];
            } else if (!tyresGone && now - tyreAt > 30000) {
                tyreAt = now;
                read(in, out, TYRES);
                int gone = 0;
                for (Object[] d : TYRES) { Integer m = miss.get((Integer) d[2]); if (m != null && m >= 3) gone++; }
                if (gone == TYRES.length) tyresGone = true;   // no tyre module on this car
                anyAt = System.currentTimeMillis();
                return;
            }
            if (one == null) return;
            Integer m = miss.get((Integer) one[2]);
            if (m != null && m >= 3) return;                    // this car does not answer it: skip, no time lost
            read(in, out, new Object[][]{one});
            anyAt = System.currentTimeMillis();
        }

        private long engAt, engSlowAt, engOffUntil, engOkAt;
        private boolean fcSet;
        private int ef, es, engMiss;

        /**
         * One read of the DS4 e-HDi engine ECU (Continental SID807) in PSA KWP on 6A8/688: "81" (start
         * communication — the only opener it answers through this car's gateway, found by the PSA test on
         * 06.12) then "21 <LID>". Record layouts: PSA-RE (prototux/PSA-RE, Apache-2.0), checked against the
         * car (rpm, coolant, battery, pedals and the turbo pressure agree with the OBD values). Read only.
         */
        private void engine(InputStream in, OutputStream out, String lid) throws Exception {
            String body = null;
            try {
                cmd(in, out, "ATSH6A8", 400); cmd(in, out, "ATCRA688", 400);
                cmd(in, out, "ATFCSH6A8", 400);   // (the PSA test may have left another header)
                if (!fcSet) { cmd(in, out, "ATFCSD300000", 400); fcSet = true; }   // same data every time: kept by the adapter
                cmd(in, out, "ATFCSM1", 400);
                // the session stays open a few seconds: "81" only when the last answer is older than that
                if (System.currentTimeMillis() - engOkAt > 3500) cmd(in, out, "81", 500);
                body = isotp(cmd(in, out, "21" + lid, 800));
                if (body == null || !body.startsWith("61")) { cmd(in, out, "81", 500); body = isotp(cmd(in, out, "21" + lid, 800)); }
            } finally {
                cmd(in, out, "ATFCSM0", 400); cmd(in, out, obdHeader, 400); cmd(in, out, "ATAR", 400);
            }
            if (body == null || !body.startsWith("61" + lid)) {
                if (++engMiss >= 3) { engOffUntil = System.currentTimeMillis() + 5 * 60000; engMiss = 0; }   // try again in 5 min
                return;
            }
            engMiss = 0; engOkAt = System.currentTimeMillis();
            byte[] d = new byte[(body.length() - 4) / 2];
            for (int i = 0; i < d.length; i++) d[i] = (byte) Integer.parseInt(body.substring(4 + i * 2, 6 + i * 2), 16);
            switch (lid) {
                case "CA":
                    put("engBoostSet", u(d, 7, 2), 0xFFFF); put("engBoost", u(d, 9, 2), 0xFFFF); put("engBaro", u(d, 11, 2), 0xFFFF);
                    put("engIat2", u(d, 6, 1) - 50, 0xFF - 50); put("engEgr", u(d, 22, 1), 0xFF); put("engVgt", u(d, 14, 1), 0xFF);
                    break;
                case "CC":
                    if (d.length < 12) return;
                    l.onPid("engCruiseOn", (d[3] >> 4) & 1); l.onPid("engLimOn", (d[3] >> 5) & 1);
                    l.onPid("engBrake", (d[3] >> 1) & 1); l.onPid("engClutch", d[3] & 1);
                    put("engCruiseSet", u(d, 11, 1), 0xFF); put("engLimSet", u(d, 12, 1), 0xFF);
                    l.onPid("engGear", d[9] & 0x3F);
                    // still looking for the 'cruise control engaged' flag: the undecoded bytes go to the drive log
                    for (int b : new int[]{4, 13, 14, 15, 24, 25}) if (b <= d.length) l.onPid("ccRaw" + b, d[b - 1] & 0xFF);
                    if (d.length >= 23) put("engAltT", u(d, 23, 1), 0xFF);
                    break;
                case "CB":
                    if (d.length < 32) return;
                    put("dpfSoot", u(d, 10, 2) / 1000f, 0xFFFF / 1000f); put("dpfAsh", u(d, 12, 1), 0xFF);
                    put("dpfLeftKm", u(d, 13, 3), 0xFFFFFF); put("dpfDp", u(d, 16, 2), 0xFFFF);
                    put("dpfAddVol", u(d, 18, 2), 0xFFFF); put("dpfAddMl", u(d, 20, 2), 0xFFFF);
                    put("dpfTemp", u(d, 26, 2), 0xFFFF);
                    l.onPid("dpfRegen", (d[27] >> 2) & 1); l.onPid("dpfAddMin", d[27] & 1);
                    put("dpfSinceKm", u(d, 29, 2), 0xFFFF); put("dpfAvgKm", u(d, 31, 2), 0xFFFF);
                    break;
                case "CD":
                    if (d.length < 11) return;
                    put("engFan", u(d, 6, 1), 0xFF); put("engAcBar", u(d, 10, 2) / 10f, 0xFFFF / 10f);
                    break;
            }
        }

        /** Big-endian unsigned value of `n` bytes from PSA byte `at` (1 = first data byte after "61 LID"). */
        private long u(byte[] d, int at, int n) {
            if (at - 1 + n > d.length) return -1;
            long v = 0;
            for (int i = 0; i < n; i++) v = (v << 8) | (d[at - 1 + i] & 0xFF);
            return v;
        }

        /** Report a value unless it is missing or the "not available" all-ones pattern. */
        private void put(String k, float v, float na) { if (v >= 0 && v != na) l.onPid(k, v); }

        /** ELM answer (single "61C7…" or multi-frame "018 0:61CA… 1:…") to one hex string, or null. */
        private String isotp(String r) {
            if (r == null) return null;
            String up = r.toUpperCase(Locale.ROOT);
            if (up.contains("NO DATA") || up.contains("ERROR") || up.contains("STOPPED")) return null;
            StringBuilder h = new StringBuilder();
            int len = -1;
            for (String t : up.trim().split("\\s+")) {
                int c = t.indexOf(':');
                if (c > 0) { h.append(t.substring(c + 1).replaceAll("[^0-9A-F]", "")); continue; }
                String x = t.replaceAll("[^0-9A-F]", "");
                if (len < 0 && h.length() == 0 && x.length() == 3) { len = Integer.parseInt(x, 16); continue; }
                h.append(x);
            }
            String s = h.toString();
            if (len > 0 && s.length() > len * 2) s = s.substring(0, len * 2);
            return s.isEmpty() ? null : s;
        }

        /** One ReadDataByIdentifier: padded (ELM formatting) or a raw 4-byte frame "03 22 hi lo" with formatting off. */
        private String ask(InputStream in, OutputStream out, int did, boolean padded) throws Exception {
            if (padded && cafOff) { cmd(in, out, "ATCAF1", 400); cafOff = false; }
            if (!padded && !cafOff) { cmd(in, out, "ATCAF0", 400); cafOff = true; }
            String r = cmd(in, out, String.format(Locale.US, padded ? "22%04X" : "0322%04X", did), 300);
            return r == null ? "" : r.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.ROOT);
        }

        private void read(InputStream in, OutputStream out, Object[][] list) throws Exception {
            int tx = -1;
            try {
                for (Object[] d : list) {
                    int did = (Integer) d[2];
                    Integer m = miss.get(did);
                    if (m != null && m >= 3) continue;
                    if ((Integer) d[0] != tx) {
                        tx = (Integer) d[0];
                        cmd(in, out, String.format(Locale.US, "ATSH%03X", tx), 400);
                        cmd(in, out, String.format(Locale.US, "ATCRA%03X", (Integer) d[1]), 400);
                    }
                    int len = (Integer) d[3];
                    String key = String.format(Locale.US, "62%04X", did);
                    String h = ask(in, out, did, !Boolean.TRUE.equals(raw));
                    int i = h.indexOf(key);
                    // Only the normal (padded) request. The raw 4-byte fallback (formatting off) made the
                    // Vgate iCar Pro drop the Bluetooth link on the first unanswered question.
                    if (i < 0 || h.length() < i + 6 + len * 2) { miss.put(did, (m == null ? 0 : m) + 1); continue; }
                    miss.put(did, 0);
                    long raw = 0;
                    for (int q = 0; q < len; q++) raw = (raw << 8) | Integer.parseInt(h.substring(i + 6 + q * 2, i + 8 + q * 2), 16);
                    if (raw == (len == 1 ? 0xFF : len == 2 ? 0xFFFF : 0xFFFFFFFFL)) {   // "not available" / "inactive"
                        if (0xD8FF == did) l.onPid((String) d[6], -1f);
                        continue;
                    }
                    float v = raw * ((Integer) d[4]) / 1e6f + (Integer) d[5];
                    if (0xDAB5 == did) lastDoorLamp = v;
                    l.onPid((String) d[6], v);
                }
            } finally {
                if (cafOff) { cmd(in, out, "ATCAF1", 400); cafOff = false; }
                if (tx >= 0) {
                    // back to the engine's OBD address for the next round
                    cmd(in, out, obdHeader, 400);
                    cmd(in, out, "ATAR", 400);
                }
            }
        }
    }

    private static volatile String obdHeader = "ATSH7DF";

    /** A supported-PID bitmap; when several units answer, their bitmaps are joined. -1 if none. */
    /** "12.6V" from an ATRV answer, NaN when it is not a plausible battery voltage. */
    static float volts(String r) {
        if (r == null) return Float.NaN;
        java.util.regex.Matcher vm = java.util.regex.Pattern.compile("(\\d{1,2}\\.\\d)\\s*V").matcher(r);
        if (!vm.find()) return Float.NaN;
        float v = Float.parseFloat(vm.group(1));
        return v >= 6 && v <= 18 ? v : Float.NaN;
    }

    static long bitmap(String r, int pid) {
        if (r == null) return -1;
        String h = r.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.ROOT);
        String key = String.format(Locale.US, "41%02X", pid);
        long bits = -1;
        for (int i = h.indexOf(key); i >= 0 && h.length() >= i + 12; i = h.indexOf(key, i + 4)) {
            long b = Long.parseLong(h.substring(i + 4, i + 12), 16);
            bits = bits < 0 ? b : bits | b;
        }
        return bits;
    }

    static int[] data(String r, int pid, int len) {
        if (r == null) return null;
        String h = r.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.ROOT);
        String key = String.format(Locale.US, "41%02X", pid);
        int i = h.indexOf(key);
        if (i < 0 || h.length() < i + 4 + len * 2) return null;
        int[] out = new int[len];
        for (int k = 0; k < len; k++) out[k] = Integer.parseInt(h.substring(i + 4 + k * 2, i + 6 + k * 2), 16);
        return out;
    }

    // ---- support: the last adapter exchanges, and one raw command sent from the support console
    private static final java.util.ArrayDeque<String> TRACE = new java.util.ArrayDeque<>();
    private static volatile String rawReq, rawResp;
    public static String trace() { synchronized (TRACE) { StringBuilder b = new StringBuilder(); for (String t : TRACE) b.append(t).append('\n'); return b.toString(); } }
    /** Sends one command to the adapter between polls; the answer, or null after 8 s. */
    public static String raw(String c) throws InterruptedException {
        // up to 4 s per command (an unanswered one waits its full time), plus the wait for the loop's turn
        int n = c.split(";").length;
        rawResp = null; rawReq = c;
        for (int i = 0; i < 30 + n * 42 && rawResp == null; i++) Thread.sleep(100);
        return rawResp;
    }

    /** The commands that put the adapter back on the engine's OBD address after a raw session. */
    public static String restoreCmds() { return "ATFCSM0;" + obdHeader + ";ATAR;ATH0;ATCAF1"; }
    private static void rawTurn(InputStream in, OutputStream out) throws Exception {
        String q = rawReq;
        if (q == null) return;
        rawReq = null;
        StringBuilder b = new StringBuilder();
        for (String c : q.split(";")) { c = c.trim(); if (!c.isEmpty()) b.append(c).append(" → ").append(cmd(in, out, c, 4000).replace('\r', ' ').trim()).append('\n'); }
        rawResp = b.toString();
    }

    private static String cmd(InputStream in, OutputStream out, String c, long timeoutMs) throws Exception {
        String r = cmd0(in, out, c, timeoutMs);
        synchronized (TRACE) {
            TRACE.addLast(String.format(java.util.Locale.US, "%tT %-10s → %s", System.currentTimeMillis(), c, r.replace('\r', ' ').replace('\n', ' ').trim()));
            while (TRACE.size() > 160) TRACE.removeFirst();
        }
        return r;
    }

    private static String cmd0(InputStream in, OutputStream out, String c, long timeoutMs) throws Exception {
        // A reply that came after the last command timed out would be read as this command's answer
        // (that glued "410C..." onto the battery voltage): drop whatever is still waiting.
        while (in.available() > 0) { if (in.read() < 0) throw new Exception("bağlantı koptu"); }
        out.write((c + "\r").getBytes("US-ASCII"));
        out.flush();
        StringBuilder sb = new StringBuilder();
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (in.available() > 0) {
                int ch = in.read();
                if (ch < 0) throw new Exception("bağlantı koptu");
                if (ch == '>') return sb.toString();
                sb.append((char) ch);
            } else {
                Thread.sleep(5);
            }
        }
        return sb.toString();
    }

    private void close() {
        Object s = socket;
        socket = null;
        try {
            if (s instanceof Socket) ((Socket) s).close();
            if (s instanceof BluetoothSocket) ((BluetoothSocket) s).close();
            if (s instanceof BleSerial) ((BleSerial) s).close();
        } catch (Exception ignored) {
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
