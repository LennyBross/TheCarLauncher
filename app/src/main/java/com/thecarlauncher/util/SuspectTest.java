package com.thecarlauncher.util;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * "Şüphe testi": the user noticed an app called Carmate that showed lights, indicators and the rest
 * of the car's data, and suspects the car gave that data only to Carmate. This checks it, read-only:
 *  1. is Carmate installed, enabled, stopped;
 *  2. how Carmate reaches the car (what its code and libraries mention: serial ports, the Topway
 *     UART service, TWUtil, canbox protocols);
 *  3. which serial devices exist and whether MyDS may read them;
 *  4. which car messages reach MyDS now over the Topway channel, compared with what it saw before
 *     (rpm 050B, battery 050C, A/C 0501/56, 58, 125) — new kinds now mean Carmate was in the way.
 * Nothing is written to the car, the canbox or the MCU. Result in files/suphe.txt; SENTINEL's
 * report carries it.
 */
public final class SuspectTest {
    private static final String[] BASELINE = {"050B", "050C", "0501/56", "0501/58", "0501/125"};
    private static volatile boolean running;

    public static String last(Context c) {
        try { return new String(java.nio.file.Files.readAllBytes(file(c).toPath()), StandardCharsets.UTF_8); } catch (Throwable t) { return ""; }
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "suphe.txt"); }

    /** Runs the test in the background (about 30 s); done is called with the report. */
    public interface Done { void accept(String report); }

    public static String start(final Context c, final Done done) {
        if (running) return "Şüphe testi zaten çalışıyor (yaklaşık 30 sn).";
        running = true;
        new Thread(new Runnable() {
            public void run() {
                String r;
                try { r = test(c.getApplicationContext()); } catch (Throwable t) { r = "Şüphe testi hata verdi: " + t; }
                running = false;
                try (FileOutputStream o = new FileOutputStream(file(c))) { o.write(r.getBytes(StandardCharsets.UTF_8)); } catch (Throwable ignored) { }
                EventLog.add("SENTINEL", "info", "şüphe testi bitti");
                if (done != null) try { done.accept(r); } catch (Throwable ignored) { }
            }
        }, "suphe").start();
        return "Şüphe testi başladı, yaklaşık 30 sn sürer.";
    }

    private static String test(Context c) throws Exception {
        StringBuilder b = new StringBuilder();
        b.append("== ŞÜPHE TESTİ · Carmate · ").append(new SimpleDateFormat("dd.MM HH:mm", Locale.US).format(new Date())).append('\n');
        b.append("Şüphe: araç bilgileri (farlar, sinyaller, dörtlü…) yalnızca Carmate'e geliyordu.\n\n");

        // 1. Carmate itself
        PackageManager pm = c.getPackageManager();
        List<PackageInfo> found = new ArrayList<>();
        for (PackageInfo p : pm.getInstalledPackages(PackageManager.GET_SERVICES | PackageManager.GET_RECEIVERS | PackageManager.GET_PERMISSIONS)) {
            String label = String.valueOf(p.applicationInfo.loadLabel(pm)).toLowerCase(Locale.ROOT);
            String pkg = p.packageName.toLowerCase(Locale.ROOT);
            if (pkg.contains("carmate") || label.contains("carmate") || label.contains("car mate")) found.add(p);
        }
        b.append("1) Carmate uygulaması\n");
        if (found.isEmpty()) b.append("   bulunamadı (kaldırılmış ya da adı farklı)\n");
        Set<String> marks = new TreeSet<>();
        for (PackageInfo p : found) {
            ApplicationInfo ai = p.applicationInfo;
            int es = pm.getApplicationEnabledSetting(p.packageName);
            boolean disabled = !ai.enabled || es == PackageManager.COMPONENT_ENABLED_STATE_DISABLED || es == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
            boolean stopped = (ai.flags & ApplicationInfo.FLAG_STOPPED) != 0;
            boolean system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            b.append("   ").append(ai.loadLabel(pm)).append(" · ").append(p.packageName).append(" · sürüm ").append(p.versionName)
             .append(system ? " · sistem uygulaması" : "").append('\n');
            b.append("   durum: ").append(disabled ? "DEVRE DIŞI" : "etkin").append(stopped ? ", durdurulmuş" : ", durdurulmamış").append('\n');
            if (p.services != null) b.append("   servisleri: ").append(p.services.length).append(" · alıcıları: ").append(p.receivers == null ? 0 : p.receivers.length).append('\n');
            marks.addAll(scanApk(ai));
        }

        // 2. how it reaches the car
        b.append("\n2) Carmate araca nasıl ulaşıyor (kodunda geçenler)\n");
        if (marks.isEmpty()) b.append("   belirgin bir iz yok\n");
        for (String m : marks) b.append("   · ").append(m).append('\n');
        boolean ownPort = false, viaTw = false;
        for (String m : marks) {
            if (m.startsWith("seri port") || m.startsWith("seri port kütüphanesi")) ownPort = true;
            if (m.startsWith("Topway")) viaTw = true;
        }

        // 3. serial devices
        b.append("\n3) Teypteki seri portlar (MyDS okuyabiliyor mu)\n");
        File[] dev = new File("/dev").listFiles();
        int ports = 0;
        if (dev != null) for (File f : dev) {
            String n = f.getName();
            if (!(n.startsWith("ttyS") || n.startsWith("ttyMT") || n.startsWith("ttyHS") || n.startsWith("ttyUSB") || n.startsWith("ttyGS") || n.startsWith("ttyACM"))) continue;
            ports++;
            b.append("   ").append(f.getPath()).append(f.canRead() ? " · okunabilir" : " · kapalı").append('\n');
        }
        if (ports == 0) b.append("   görünmüyor\n");

        // 4. what reaches MyDS now
        b.append("\n4) Şu an MyDS'e gelen araç mesajları (25 sn dinlendi, yalnızca dinleme)\n");
        TwSniffService.launch(c, "");
        Thread.sleep(25000);
        String kinds = TwSniffService.read(c, "tw_kinds.txt");
        TwSniffService.kill(c);
        Set<String> now = new LinkedHashSet<>();
        Matcher mt = Pattern.compile("(?m)^([0-9A-F]{4}(?:/\\d+)?) ×").matcher(kinds);
        while (mt.find()) now.add(mt.group(1));
        Set<String> base = new TreeSet<>(java.util.Arrays.asList(BASELINE));
        List<String> fresh = new ArrayList<>();
        for (String k : now) if (!base.contains(k)) fresh.add(k);
        b.append("   gelen türler: ").append(now.isEmpty() ? "hiç (dinleyici açılamadı ya da kontak kapalı)" : now.toString()).append('\n');
        b.append("   önceden görülenler: ").append(base).append('\n');
        b.append("   YENİ: ").append(fresh.isEmpty() ? "yok" : fresh.toString()).append('\n');
        if (!now.isEmpty()) {
            b.append("   ayrıntı:\n");
            for (String ln : kinds.split("\n")) for (String k : fresh) if (ln.startsWith(k + " ")) b.append("     ").append(ln).append('\n');
        }

        // verdict
        boolean carmateOff = false;
        for (PackageInfo p : found) {
            int es = pm.getApplicationEnabledSetting(p.packageName);
            if (!p.applicationInfo.enabled || es == PackageManager.COMPONENT_ENABLED_STATE_DISABLED || es == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    || (p.applicationInfo.flags & ApplicationInfo.FLAG_STOPPED) != 0) carmateOff = true;
        }
        b.append("\n== SONUÇ\n");
        if (!fresh.isEmpty() && carmateOff)
            b.append("DOĞRULANDI: Carmate kapalıyken MyDS'e daha önce hiç gelmeyen ").append(fresh.size()).append(" tür araç mesajı geliyor. Carmate bu verilerin yolunu tutuyordu. Bu mesajları çözüp MyDS'te gösterebiliriz.\n");
        else if (!fresh.isEmpty())
            b.append("KISMEN: MyDS'e yeni araç mesajları geliyor ama Carmate kapalı görünmüyor; Carmate'le ilgisi kesin değil. Carmate'i kapatıp testi tekrarla.\n");
        else if (now.isEmpty())
            b.append("SONUÇ YOK: araç kanalı dinlenemedi (kontak kapalı olabilir). Motor çalışırken tekrar dene.\n");
        else if (ownPort)
            b.append("ŞÜPHE YARI DOĞRU: Araç bilgileri kanbox'tan seri port üzerinden geliyor ve Carmate o portu kendisi okuyordu. Teybin kendi servisi (MyDS'in dinlediği yol) bu bilgileri dağıtmıyor; Carmate kapalıyken de MyDS'e yeni bir şey gelmedi. "
                    + "Yani bilgiler 'yalnızca Carmate'e' değil, kanbox'ı doğrudan okuyan uygulamaya geliyor. MyDS'in aynı portu okuması gerekir (3. bölümde okunabilir port var mı ona bakılmalı).\n");
        else if (viaTw)
            b.append("ŞÜPHE DOĞRULANMADI: Carmate de teybin kendi servisini kullanıyor ve Carmate kapalıyken MyDS'e yeni mesaj gelmedi. Fark büyük ihtimalle Carmate'in kanbox'a veri isteği göndermesinden geliyor (MyDS hiçbir şey göndermiyor).\n");
        else
            b.append("ŞÜPHE DOĞRULANMADI: Carmate kapalıyken MyDS'e yeni bir araç mesajı gelmedi ve Carmate'in araca nasıl ulaştığı kodundan anlaşılamadı.\n");
        return b.toString();
    }

    /** What a package's code and libraries mention about reaching the car (read-only look at its APK). */
    private static Set<String> scanApk(ApplicationInfo ai) {
        Set<String> out = new TreeSet<>();
        String[][] keys = {
                {"/dev/ttyS", "seri port: /dev/ttyS…"}, {"/dev/ttyMT", "seri port: /dev/ttyMT…"}, {"/dev/ttyHS", "seri port: /dev/ttyHS…"},
                {"SerialPort", "seri port sınıfı (SerialPort)"}, {"libserial_port", "seri port kütüphanesi (libserial_port)"},
                {"com.tw.uart", "Topway UART servisi (com.tw.uart)"}, {"android.tw.john.TWUtil", "Topway TWUtil (teybin kendi kanalı)"},
                {"canbox", "kelime: canbox"}, {"CanBox", "kelime: CanBox"}, {"Raise", "kanbox markası: Raise"}, {"Hiworld", "kanbox markası: Hiworld"},
                {"XinBaRui", "kanbox markası: XinBaRui"}, {"Simple", "kanbox markası: Simple(?)"}, {"PSA", "PSA (Peugeot/Citroën) protokolü"},
                {"turn_signal", "sinyal (turn_signal)"}, {"hazard", "dörtlü (hazard)"}, {"high_beam", "uzun far (high_beam)"}
        };
        List<String> files = new ArrayList<>();
        files.add(ai.sourceDir);
        if (ai.splitSourceDirs != null) java.util.Collections.addAll(files, ai.splitSourceDirs);
        for (String path : files) {
            if (path == null) continue;
            try (ZipFile z = new ZipFile(path)) {
                Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    String n = e.getName();
                    if (n.startsWith("lib/") && n.endsWith(".so")) {
                        String ln = n.substring(n.lastIndexOf('/') + 1);
                        out.add("kütüphane: " + ln);
                        if (ln.contains("serial")) out.add("seri port kütüphanesi (" + ln + ")");
                    }
                    if (!(n.endsWith(".dex") || n.endsWith(".so")) || e.getSize() > 40_000_000) continue;
                    byte[] data;
                    try (InputStream in = z.getInputStream(e)) { data = readAll(in); }
                    String s = new String(data, StandardCharsets.ISO_8859_1);
                    for (String[] k : keys) if (s.contains(k[0])) out.add(k[1]);
                }
            } catch (Throwable ignored) { }
        }
        // the native library folder too (installed libs)
        if (ai.nativeLibraryDir != null) {
            File[] fs = new File(ai.nativeLibraryDir).listFiles();
            if (fs != null) for (File f : fs) { out.add("kütüphane: " + f.getName()); if (f.getName().contains("serial")) out.add("seri port kütüphanesi (" + f.getName() + ")"); }
        }
        return out;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[65536]; int r;
        while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
        return o.toByteArray();
    }
}
