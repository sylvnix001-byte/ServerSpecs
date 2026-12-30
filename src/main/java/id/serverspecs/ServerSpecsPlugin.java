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
import oshi.software.os.FileSystem;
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

    private static final String LOOKUP_SCHEME = "https";
    private static final String LOOKUP_HOST = "ipinfo.io";
    private static final String LOOKUP_PATH = "json";

    private static final String SPEED_SCHEME = "https";
    private static final String SPEED_HOST = "https://cloudflare.com";
    private static final long DOWNLOAD_BYTES = 25_000_000L;
    private static final int UPLOAD_BYTES = 10_000_000;

    private final AtomicBoolean speedtestRunning = new AtomicBoolean(false);

    @Override
    public void onEnable() {
        var cmd = getCommand("serverspecs");
        if (cmd != null) {
            cmd.setExecutor(this);
        }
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
                    List<String> lines = runSpeedtest();
                    sendLinesSync(sender, lines);
                } finally {
                    speedtestRunning.set(false);
                }
            });
            return true;
        }

        sender.sendMessage(ChatColor.YELLOW + "Mengambil data spesifikasi mesin, jaringan & provider (~1-2 detik)...");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            List<String> lines = collectSpecs();
            sendLinesSync(sender, lines);
        });
        return true;
    }

    private void sendLinesSync(CommandSender sender, List<String> lines) {
        Bukkit.getScheduler().runTask(this, () -> {
            for (String line : lines) {
                sender.sendMessage(line);
            }
        });
    }

    private List<String> runSpeedtest() {
        List<String> out = new ArrayList<>();
        out.add(ChatColor.DARK_GRAY + "========================================");
        out.add(ChatColor.GOLD + "" + ChatColor.BOLD + "  ServerSpecs 1.0 " + ChatColor.GRAY + "- Speedtest Internet Node");
        out.add(ChatColor.DARK_GRAY + "========================================");

        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(6))
                    .build();

            String downBase = SPEED_SCHEME + "://" + SPEED_HOST + "/__down";
            String upUrl = SPEED_SCHEME + "://" + SPEED_HOST + "/__up";

            // 1. Ping HTTP (rata-rata 3 percobaan)
            long totalPingNs = 0L;
            int pingSuccess = 0;
            for (int i = 0; i < 3; i++) {
                long t0 = System.nanoTime();
                HttpRequest pingReq = HttpRequest.newBuilder()
                        .uri(URI.create(downBase + "?bytes=0"))
                        .timeout(Duration.ofSeconds(5))
                        .GET()
                        .build();
                HttpResponse<Void> pingResp = client.send(pingReq, HttpResponse.BodyHandlers.discarding());
                long elapsed = System.nanoTime() - t0;
                if (pingResp.statusCode() >= 200 && pingResp.statusCode() < 400) {
                    totalPingNs += elapsed;
                    pingSuccess++;
                }
            }
            if (pingSuccess > 0) {
                double avgMs = (totalPingNs / (double) pingSuccess) / 1_000_000.0;
                out.add(kv("Ping HTTP (Cloudflare)", String.format(Locale.US, "%.1f ms", avgMs)));
            } else {
                out.add(kv("Ping HTTP (Cloudflare)", "Gagal diukur"));
            }

            // 2. Download 25 MB (streaming agar hemat RAM)
            HttpRequest downReq = HttpRequest.newBuilder()
                    .uri(URI.create(downBase + "?bytes=" + DOWNLOAD_BYTES))
                    .timeout(Duration.ofSeconds(30))
                    .GET()
                    .build();
            long dlStart = System.nanoTime();
            HttpResponse<InputStream> downResp = client.send(downReq, HttpResponse.BodyHandlers.ofInputStream());
            long downloaded = 0L;
            try (InputStream in = downResp.body()) {
                byte[] buf = new byte[16384];
                int read;
                while ((read = in.read(buf)) != -1) {
                    downloaded += read;
                }
            }
            long dlElapsedNs = Math.max(1L, System.nanoTime() - dlStart);
            if (downResp.statusCode() == 200 && downloaded > 0) {
                double dlSeconds = dlElapsedNs / 1_000_000_000.0;
                double dlMbps = (downloaded * 8.0) / (dlSeconds * 1_000_000.0);
                out.add(kv("Download", String.format(Locale.US, "%.2f Mbps (%.2f MB dalam %.2f dtk)",
                        dlMbps, downloaded / 1_000_000.0, dlSeconds)));
            } else {
                out.add(kv("Download", "Gagal (HTTP " + downResp.statusCode() + ")"));
            }

            // 3. Upload 10 MB
            byte[] payload = new byte[UPLOAD_BYTES];
            HttpRequest upReq = HttpRequest.newBuilder()
                    .uri(URI.create(upUrl))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                    .build();
            long ulStart = System.nanoTime();
            HttpResponse<Void> upResp = client.send(upReq, HttpResponse.BodyHandlers.discarding());
            long ulElapsedNs = Math.max(1L, System.nanoTime() - ulStart);
            if (upResp.statusCode() >= 200 && upResp.statusCode() < 300) {
                double ulSeconds = ulElapsedNs / 1_000_000_000.0;
                double ulMbps = (UPLOAD_BYTES * 8.0) / (ulSeconds * 1_000_000.0);
                out.add(kv("Upload", String.format(Locale.US, "%.2f Mbps (%.2f MB dalam %.2f dtk)",
                        ulMbps, UPLOAD_BYTES / 1_000_000.0, ulSeconds)));
            } else {
                out.add(kv("Upload", "Gagal (HTTP " + upResp.statusCode() + ")"));
            }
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

        // Provider & Tipe Mesin (VPS/VM vs Bare Metal)
        out.add(section("Provider & Tipe Mesin"));
        out.add(kv("Tipe Mesin", detectMachineType(cs)));
        appendProviderInfo(out);

        // Sistem & Server
        out.add(section("Sistem & Server"));
        out.add(kv("OS", os + " (" + System.getProperty("os.arch") + ")"));
        out.add(kv("Host/Board", safe(cs.getManufacturer()) + " " + safe(cs.getModel())));
        out.add(kv("Uptime Host", formatDuration(os.getSystemUptime())));
        out.add(kv("Server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion() + " | Java " + System.getProperty("java.version")));
