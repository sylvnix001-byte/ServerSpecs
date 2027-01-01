package id.serverspecs.ui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/**
 * Helper tampilan chat modern, bersih, dan mudah dipindai menggunakan Adventure API bawaan Paper.
 */
public final class ChatUi {

    public static final TextColor ACCENT = TextColor.color(0x38BDF8);      // Sky Blue
    public static final TextColor ACCENT_ALT = TextColor.color(0x818CF8);  // Indigo Soft
    public static final TextColor TITLE = TextColor.color(0xF8FAFC);       // Crisp White
    public static final TextColor LABEL = TextColor.color(0x94A3B8);       // Slate Gray
    public static final TextColor VALUE = TextColor.color(0xE2E8F0);       // Light Slate
    public static final TextColor MUTED = TextColor.color(0x64748B);       // Muted Gray
    public static final TextColor OK = TextColor.color(0x4ADE80);          // Mint Green
    public static final TextColor WARN = TextColor.color(0xFBBF24);        // Amber
    public static final TextColor BAD = TextColor.color(0xF87171);         // Soft Red

    private static final DecimalFormatSymbols SYMBOLS = DecimalFormatSymbols.getInstance(Locale.US);
    private static final DecimalFormat DF_1 = new DecimalFormat("0.0", SYMBOLS);
    private static final DecimalFormat DF_2 = new DecimalFormat("0.00", SYMBOLS);

    private ChatUi() {}

    public static void send(CommandSender sender, Component component) {
        sender.sendMessage(component);
    }

    public static void sendInfo(CommandSender sender, String message) {
        sender.sendMessage(Component.empty()
                .append(Component.text("▎ ", ACCENT, TextDecoration.BOLD))
                .append(Component.text("ServerSpecs", TITLE, TextDecoration.BOLD))
                .append(Component.text(" · ", MUTED))
                .append(Component.text(message, VALUE)));
    }

    public static void sendSuccess(CommandSender sender, String message) {
        sender.sendMessage(Component.empty()
                .append(Component.text("✔ ", OK, TextDecoration.BOLD))
                .append(Component.text(message, VALUE)));
    }

    public static void sendWarn(CommandSender sender, String message) {
        sender.sendMessage(Component.empty()
                .append(Component.text("▲ ", WARN, TextDecoration.BOLD))
                .append(Component.text(message, WARN)));
    }

    public static void sendError(CommandSender sender, String message) {
        sender.sendMessage(Component.empty()
                .append(Component.text("✖ ", BAD, TextDecoration.BOLD))
                .append(Component.text(message, BAD)));
    }

    public static Component header(String title, String subtitle) {
        TextComponent.Builder b = Component.text()
                .append(Component.text("▎ ", ACCENT, TextDecoration.BOLD))
                .append(Component.text(title, TITLE, TextDecoration.BOLD));
        if (subtitle != null && !subtitle.isBlank()) {
            b.append(Component.text("  ", MUTED))
             .append(Component.text(subtitle, MUTED));
        }
        return b.build();
    }

    public static Component divider() {
        return Component.text("▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬", TextColor.color(0x334155));
    }

    public static Component section(String title) {
        return Component.text()
                .append(Component.text("▸ ", ACCENT_ALT, TextDecoration.BOLD))
                .append(Component.text(title, ACCENT, TextDecoration.BOLD))
                .build();
    }

    public static Component row(String key, String value) {
        return row(key, Component.text(value == null || value.isBlank() ? "Tidak tersedia" : value, VALUE));
    }

    public static Component row(String key, Component value) {
        return Component.text()
                .append(Component.text("  ", MUTED))
                .append(Component.text(key, LABEL))
                .append(Component.text(": ", MUTED))
                .append(value)
                .build();
    }

    public static Component note(String text) {
        return Component.text("  " + text, MUTED, TextDecoration.ITALIC);
    }

    public static Component progressBar(double ratio, int length) {
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        int filled = (int) Math.round(clamped * length);
        TextColor fillColor = colorForUsage(clamped);
        return Component.text()
                .append(Component.text("▰".repeat(filled), fillColor))
                .append(Component.text("▱".repeat(Math.max(0, length - filled)), TextColor.color(0x334155)))
                .append(Component.text(" " + DF_1.format(clamped * 100.0) + "%", fillColor))
                .build();
    }

    public static TextColor colorForUsage(double ratio) {
        if (ratio < 0.65) return OK;
        if (ratio < 0.85) return WARN;
        return BAD;
    }

    public static TextColor colorForTps(double tps) {
        if (tps >= 18.5) return OK;
        if (tps >= 15.0) return WARN;
        return BAD;
    }

    public static TextColor colorForPing(double ms) {
        if (ms <= 50.0) return OK;
        if (ms <= 120.0) return WARN;
        return BAD;
    }

    public static TextColor colorForSpeed(double mbps) {
        if (mbps >= 200.0) return OK;
        if (mbps >= 50.0) return ACCENT;
        if (mbps >= 15.0) return WARN;
        return BAD;
    }

    public static Component navFooter(CommandSender sender, String label, String activeTab, boolean enabled) {
        if (!enabled || !(sender instanceof Player)) {
            return Component.empty();
        }
        return Component.text()
                .append(navTab("Ringkasan", "/" + label, activeTab.equals("overview"), "Lihat ringkasan semua spesifikasi"))
                .append(Component.text(" "))
                .append(navTab("CPU", "/" + label + " cpu", activeTab.equals("cpu"), "Detail prosesor, core, frekuensi & beban"))
                .append(Component.text(" "))
                .append(navTab("RAM", "/" + label + " ram", activeTab.equals("ram"), "Detail jenis RAM (DDR/ECC), slot, swap & JVM"))
                .append(Component.text(" "))
                .append(navTab("Disk", "/" + label + " disk", activeTab.equals("disk"), "Detail storage NVMe/SSD/HDD & partisi"))
                .append(Component.text(" "))
                .append(navTab("Net", "/" + label + " net", activeTab.equals("net"), "Detail koneksi, IPv4/IPv6 publik & ISP"))
                .append(Component.text(" "))
                .append(navTab("MC", "/" + label + " mc", activeTab.equals("mc"), "Detail Paper, TPS, MSPT, chunk & plugin"))
                .append(Component.text(" "))
                .append(navTab("Speedtest", "/" + label + " speedtest", activeTab.equals("speedtest"), "Jalankan uji kecepatan internet server"))
                .build();
    }

    private static Component navTab(String text, String command, boolean active, String hoverText) {
        TextColor fg = active ? TextColor.color(0x0F172A) : ACCENT;
        Component labelComp = active
                ? Component.text("[" + text + "]", TITLE, TextDecoration.BOLD)
                : Component.text("[" + text + "]", fg);
        return labelComp
                .hoverEvent(HoverEvent.showText(Component.text(hoverText + "\n" + command, VALUE)))
                .clickEvent(ClickEvent.runCommand(command));
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0) return "Tidak diketahui";
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return DF_1.format(kb) + " KB";
        double mb = kb / 1024.0;
        if (mb < 1024.0) return DF_1.format(mb) + " MB";
        double gb = mb / 1024.0;
        if (gb < 1024.0) return DF_2.format(gb) + " GB";
        double tb = gb / 1024.0;
        return DF_2.format(tb) + " TB";
    }

    public static String formatBitsPerSec(long bps) {
        if (bps <= 0) return "Tidak terdeteksi";
        if (bps >= 1_000_000_000L) return DF_2.format(bps / 1_000_000_000.0) + " Gbps";
        if (bps >= 1_000_000L) return DF_1.format(bps / 1_000_000.0) + " Mbps";
        if (bps >= 1_000L) return DF_1.format(bps / 1_000.0) + " Kbps";
        return bps + " bps";
    }

    public static String formatMbps(double mbps) {
        if (mbps < 0) return "Gagal";
        if (mbps >= 1000.0) {
            return DF_2.format(mbps) + " Mbps (" + DF_2.format(mbps / 1000.0) + " Gbps)";
        }
        return DF_2.format(mbps) + " Mbps";
    }

    public static String formatFreqHz(long hz) {
        if (hz <= 0) return "Tidak diketahui";
        if (hz >= 1_000_000_000L) return DF_2.format(hz / 1_000_000_000.0) + " GHz";
        if (hz >= 1_000_000L) return DF_1.format(hz / 1_000_000.0) + " MHz";
        return hz + " Hz";
    }

    public static String formatDuration(long seconds) {
        if (seconds < 0) return "Tidak diketahui";
        long days = seconds / 86400;
        long hours = (seconds % 86400) / 3600;
        long mins = (seconds % 3600) / 60;
        long secs = seconds % 60;
        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append("h ");
        if (hours > 0 || days > 0) sb.append(hours).append("j ");
        if (mins > 0 || hours > 0 || days > 0) sb.append(mins).append("m ");
        sb.append(secs).append("d");
        return sb.toString().trim();
    }

    public static String formatDecimal(double value) {
        return DF_2.format(value);
    }

    public static String formatOneDecimal(double value) {
        return DF_1.format(value);
    }

    public static String maskIp(String ip, boolean shouldMask) {
        if (!shouldMask || ip == null || ip.isBlank() || ip.equals("Tidak tersedia")) {
            return ip == null || ip.isBlank() ? "Tidak tersedia" : ip;
        }
        if (ip.contains(".")) {
            String[] parts = ip.split("\\.");
            if (parts.length == 4) {
                return parts[0] + "." + parts[1] + ".***.***";
            }
        } else if (ip.contains(":")) {
            String[] parts = ip.split(":");
            if (parts.length >= 2) {
                return parts[0] + ":" + parts[1] + ":****:****";
            }
        }
        return "***";
    }

    public static String speedRating(double downloadMbps) {
        if (downloadMbps >= 1000.0) return "Ultra (Kelas Datacenter)";
        if (downloadMbps >= 300.0) return "Sangat Cepat";
        if (downloadMbps >= 100.0) return "Cepat";
        if (downloadMbps >= 25.0) return "Standar";
        if (downloadMbps > 0.0) return "Lambat";
        return "Tidak Terukur";
    }

    public static Component badge(String text, TextColor color) {
        return Component.text("[" + text + "]", color, TextDecoration.BOLD);
    }

    public static Component plain(String text) {
        return Component.text(text, NamedTextColor.GRAY);
    }
}
