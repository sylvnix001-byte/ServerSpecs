package id.serverspecs;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.ComputerSystem;
import oshi.hardware.GlobalMemory;
import oshi.hardware.HardwareAbstractionLayer;
import oshi.hardware.NetworkIF;
import oshi.hardware.PhysicalMemory;
import oshi.software.os.OSFileStore;
import oshi.software.os.OperatingSystem;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ServerSpecsPlugin extends JavaPlugin implements CommandExecutor {

    private static final String LOOKUP_URL = "https://ipinfo.io";
    private static final String SPEED_BASE = "https://cloudflare.com";
    private static final long DOWNLOAD_BYTES = 25_000_000L;
    private static final int UPLOAD_BYTES = 10_000_000;

    private final AtomicBoolean speedtestRunning = new AtomicBoolean(false);

    @Override
    public void onEnable() {
        var cmd = getCommand("serverspecs");
        if (cmd != null) cmd.setExecutor(this);
        getLogger().info("ServerSpecs 1.0 aktif! Gunakan /specs atau /specs speedtest.");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("speedtest")) {
            if (!speedtestRunning.compareAndSet(false, true)) {
                sender.sendMessage(ChatColor.RED + "Speedtest sedang berjalan, tunggu sampai selesai.");
                return true;
            }
            sender.sendMessage(ChatColor.YELLOW + "Menjalankan speedtest internet node (ping, download 25 MB, upload 10 MB)...");
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try {
                    sendLinesSync(sender, runSpeedtest());
                } finally {
                    speedtestRunning.set(false);
                }
            });
            return true;
        }
        sender.sendMessage(ChatColor.YELLOW + "Mengambil data spesifikasi mesin, jaringan & provider (~1-2 detik)...");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> sendLinesSync(sender, collectSpecs()));
        return true;
    }

    private void sendLinesSync(CommandSender sender, List<String> lines) {
        Bukkit.getScheduler().runTask(this, () -> lines.forEach(sender::sendMessage));
    }

    private List<String> runSpeedtest() {
        List<String> out = new ArrayList<>();
        out.add(ChatColor.DARK_GRAY + "========================================");
        out.add(ChatColor.GOLD + "" + ChatColor.BOLD + "  ServerSpecs 1.0 " + ChatColor.GRAY + "- Speedtest Internet Node");
        out.add(ChatColor.DARK_GRAY + "========================================");
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
            String downBase = SPEED_BASE + "/__down";

            long totalPingNs = 0L;
            int pingOk = 0;
            for (int i = 0; i < 3; i++) {
                long t0 = System.nanoTime();
                HttpRequest req = HttpRequest.newBuilder().uri(URI.create(downBase + "?bytes=0")).timeout(Duration.ofSeconds(5)).GET().build();
                HttpResponse<Void> resp = client.send(req, HttpResponse.BodyHandlers.discarding());
                long dt = System.nanoTime() - t0;
                if (resp.statusCode() >= 200 && resp.statusCode() < 400) {
                    totalPingNs += dt;
                    pingOk++;
                }
            }
            out.add(kv("Ping HTTP (Cloudflare)", pingOk > 0 ? String.format(Locale.US, "%.1f ms", (totalPingNs / (double) pingOk) / 1_000_000.0) : "Gagal diukur"));

            HttpRequest downReq = HttpRequest.newBuilder().uri(URI.create(downBase + "?bytes=" + DOWNLOAD_BYTES)).timeout(Duration.ofSeconds(30)).GET().build();
            long dlStart = System.nanoTime();
            HttpResponse<InputStream> downResp = client.send(downReq, HttpResponse.BodyHandlers.ofInputStream());
            long downloaded = 0L;
            try (InputStream in = downResp.body()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) downloaded += n;
            }
            double dlSec = Math.max(1L, System.nanoTime() - dlStart) / 1_000_000_000.0;
            out.add(downResp.statusCode() == 200 && downloaded > 0
                    ? kv("Download", String.format(Locale.US, "%.2f Mbps (%.2f MB dalam %.2f dtk)", (downloaded * 8.0) / (dlSec * 1_000_000.0), downloaded / 1_000_000.0, dlSec))
                    : kv("Download", "Gagal (HTTP " + downResp.statusCode() + ")"));

            byte[] payload = new byte[UPLOAD_BYTES];
            HttpRequest upReq = HttpRequest.newBuilder().uri(URI.create(SPEED_BASE + "/__up")).timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/octet-stream").POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build();
            long ulStart = System.nanoTime();
            HttpResponse<Void> upResp = client.send(upReq, HttpResponse.BodyHandlers.discarding());
            double ulSec = Math.max(1L, System.nanoTime() - ulStart) / 1_000_000_000.0;
            out.add(upResp.statusCode() >= 200 && upResp.statusCode() < 300
                    ? kv("Upload", String.format(Locale.US, "%.2f Mbps (%.2f MB dalam %.2f dtk)", (UPLOAD_BYTES * 8.0) / (ulSec * 1_000_000.0), UPLOAD_BYTES / 1_000_000.0, ulSec))
                    : kv("Upload", "Gagal (HTTP " + upResp.statusCode() + ")"));
        } catch (Exception e) {
            out.add(kv("Status", "Gagal menjalankan speedtest (" + e.getClass().getSimpleName() + ")"));
        }
        out.add(ChatColor.DARK_GRAY + "========================================");
        return out;
    }

    private List<String> collectSpecs() {
        List<String> out = new ArrayList<>();
        SystemInfo si = new SystemInfo();
        OperatingSystem os = si.getOperatingSystem();
        HardwareAbstractionLayer hal = si.getHardware();
        ComputerSystem cs = hal.getComputerSystem();
        CentralProcessor cpu = hal.getProcessor();
        CentralProcessor.ProcessorIdentifier cpuId = cpu.getProcessorIdentifier();
        GlobalMemory mem = hal.getMemory();

        long[] prevTicks = cpu.getSystemCpuLoadTicks();
        List<NetworkIF> nics = hal.getNetworkIFs();
        long[] rxBefore = new long[nics.size()];
        long[] txBefore = new long[nics.size()];
        for (int i = 0; i < nics.size(); i++) {
            nics.get(i).updateAttributes();
            rxBefore[i] = nics.get(i).getBytesRecv();
            txBefore[i] = nics.get(i).getBytesSent();
        }
        try {
            Thread.sleep(1000L);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        double cpuLoadPct = cpu.getSystemCpuLoadBetweenTicks(prevTicks) * 100.0;

        out.add(ChatColor.DARK_GRAY + "========================================");
        out.add(ChatColor.GOLD + "" + ChatColor.BOLD + "  ServerSpecs 1.0 " + ChatColor.GRAY + "- Spesifikasi Mesin Host");
        out.add(ChatColor.DARK_GRAY + "========================================");

        out.add(section("Provider & Tipe Mesin"));
        out.add(kv("Tipe Mesin", detectMachineType(cs)));
        appendProviderInfo(out);

        out.add(section("Sistem & Server"));
        out.add(kv("OS", os + " (" + System.getProperty("os.arch") + ")"));
        out.add(kv("Host/Board", safe(cs.getManufacturer()) + " " + safe(cs.getModel())));
        out.add(kv("Uptime Host", formatDuration(os.getSystemUptime())));
        out.add(kv("Server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion() + " | Java " + System.getProperty("java.version")));
        double[] tps = Bukkit.getTPS();
        out.add(kv("TPS (1m/5m/15m)", String.format(Locale.US, "%.2f / %.2f / %.2f", tps[0], tps[1], tps[2])));

        out.add(section("Prosesor (CPU)"));
        out.add(kv("Model", safe(cpuId.getName())));
        out.add(kv("Vendor / Arch", safe(cpuId.getVendor()) + " | " + (cpuId.isCpu64bit() ? "64-bit" : "32-bit")));
        out.add(kv("Core / Thread", cpu.getPhysicalProcessorCount() + " core fisik / " + cpu.getLogicalProcessorCount() + " thread logis"));
        out.add(kv("Clock Base / Max", formatHz(cpuId.getVendorFreq()) + " / " + formatHz(cpu.getMaxFreq())));
        out.add(kv("Beban CPU Host", String.format(Locale.US, "%.1f%%", cpuLoadPct)));

        long totalRam = mem.getTotal();
        long usedRam = totalRam - mem.getAvailable();
        out.add(section("Memori (RAM & JVM)"));
        out.add(kv("RAM Mesin", formatBytes(usedRam) + " / " + formatBytes(totalRam) + String.format(Locale.US, " (%.1f%%)", totalRam > 0 ? (usedRam * 100.0 / totalRam) : 0.0)));
        out.add(kv("Swap Mesin", formatBytes(mem.getVirtualMemory().getSwapUsed()) + " / " + formatBytes(mem.getVirtualMemory().getSwapTotal())));
        List<PhysicalMemory> sticks = mem.getPhysicalMemory();
        if (sticks.isEmpty()) {
            out.add(kv("Detail Modul RAM", "Tidak diekspos oleh hypervisor/container"));
        } else {
            for (int i = 0; i < sticks.size(); i++) {
                PhysicalMemory pm = sticks.get(i);
                String spd = pm.getClockSpeed() > 0 ? (pm.getClockSpeed() / 1_000_000L) + " MHz" : "N/A";
