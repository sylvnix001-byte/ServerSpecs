package id.serverspecs;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.*;
import org.bukkit.plugin.java.JavaPlugin;
import oshi.SystemInfo;
import oshi.hardware.*;
import oshi.software.os.OSFileStore;

import java.io.InputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.*;

public final class ServerSpecsPlugin extends JavaPlugin implements CommandExecutor {
    private static final String LOOKUP_URL = "https://" + "ipinfo.io" + "/json";
    private static final String SPEED_BASE = "https://" + "speed." + "cloudflare.com";
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Override
    public void onEnable() {
        var cmd = getCommand("serverspecs");
        if (cmd != null) cmd.setExecutor(this);
        getLogger().info("ServerSpecs 1.0 aktif! Command: /specs | /specs speedtest");
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String l, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("speedtest")) {
            if (!running.compareAndSet(false, true)) {
                s.sendMessage(ChatColor.RED + "Speedtest sedang berjalan, tunggu sebentar.");
                return true;
            }
            s.sendMessage(ChatColor.YELLOW + "Menjalankan speedtest (ping, download 25 MB, upload 10 MB)...");
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try { send(s, runSpeedtest()); } finally { running.set(false); }
            });
            return true;
        }
        s.sendMessage(ChatColor.YELLOW + "Mengambil data spesifikasi lengkap mesin, jaringan & provider...");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> send(s, collectSpecs()));
        return true;
    }

    private void send(CommandSender s, List<String> lines) {
        Bukkit.getScheduler().runTask(this, () -> lines.forEach(s::sendMessage));
    }

    private List<String> runSpeedtest() {
        List<String> out = new ArrayList<>();
        out.add(ChatColor.DARK_GRAY + "========================================");
        out.add(ChatColor.GOLD + "" + ChatColor.BOLD + "  ServerSpecs 1.0 " + ChatColor.GRAY + "- Speedtest Internet Node");
        out.add(ChatColor.DARK_GRAY + "========================================");
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
            String down = SPEED_BASE + "/__down";
            long pingNs = 0L;
            int ok = 0;
            for (int i = 0; i < 3; i++) {
                long t0 = System.nanoTime();
                var r = client.send(HttpRequest.newBuilder(URI.create(down + "?bytes=0")).timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.discarding());
                if (r.statusCode() >= 200 && r.statusCode() < 400) { pingNs += System.nanoTime() - t0; ok++; }
            }
            out.add(kv("Ping HTTP (Cloudflare)", ok > 0 ? String.format(Locale.US, "%.1f ms", (pingNs / (double) ok) / 1e6) : "Gagal"));

            long got = 0L, tDl = System.nanoTime();
            var dlResp = client.send(HttpRequest.newBuilder(URI.create(down + "?bytes=25000000")).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = dlResp.body()) {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) != -1; ) got += n;
            }
            double dlSec = Math.max(1L, System.nanoTime() - tDl) / 1e9;
            out.add(dlResp.statusCode() == 200 && got > 0
                    ? kv("Download", String.format(Locale.US, "%.2f Mbps (%.2f MB dalam %.2f dtk)", (got * 8.0) / (dlSec * 1e6), got / 1e6, dlSec))
                    : kv("Download", "Gagal (HTTP " + dlResp.statusCode() + ")"));

            byte[] up = new byte[10_000_000];
            long tUl = System.nanoTime();
            var ulResp = client.send(HttpRequest.newBuilder(URI.create(SPEED_BASE + "/__up")).timeout(Duration.ofSeconds(30)).header("Content-Type", "application/octet-stream").POST(HttpRequest.BodyPublishers.ofByteArray(up)).build(), HttpResponse.BodyHandlers.discarding());
            double ulSec = Math.max(1L, System.nanoTime() - tUl) / 1e9;
            out.add(ulResp.statusCode() >= 200 && ulResp.statusCode() < 300
                    ? kv("Upload", String.format(Locale.US, "%.2f Mbps (%.2f MB dalam %.2f dtk)", (up.length * 8.0) / (ulSec * 1e6), up.length / 1e6, ulSec))
                    : kv("Upload", "Gagal (HTTP " + ulResp.statusCode() + ")"));
        } catch (Exception e) { out.add(kv("Error", e.getClass().getSimpleName())); }
        out.add(ChatColor.DARK_GRAY + "========================================");
        return out;
    }

    private List<String> collectSpecs() {
        List<String> out = new ArrayList<>();
        SystemInfo si = new SystemInfo();
        var os = si.getOperatingSystem();
        var hal = si.getHardware();
        var cs = hal.getComputerSystem();
        var cpu = hal.getProcessor();
        var cid = cpu.getProcessorIdentifier();
        var mem = hal.getMemory();
        long[] prev = cpu.getSystemCpuLoadTicks();
        List<NetworkIF> nics = hal.getNetworkIFs();
        long[] rx0 = new long[nics.size()], tx0 = new long[nics.size()];
        for (int i = 0; i < nics.size(); i++) { nics.get(i).updateAttributes(); rx0[i] = nics.get(i).getBytesRecv(); tx0[i] = nics.get(i).getBytesSent(); }
        try { Thread.sleep(1000L); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }

        out.add(ChatColor.DARK_GRAY + "========================================");
        out.add(ChatColor.GOLD + "" + ChatColor.BOLD + "  ServerSpecs 1.0 " + ChatColor.GRAY + "- Spesifikasi Mesin Host");
        out.add(ChatColor.DARK_GRAY + "========================================");

        out.add(sec("Provider & Tipe Mesin"));
        out.add(kv("Tipe Mesin", machineType(cs)));
        appendProvider(out);

        out.add(sec("Sistem & Server"));
        out.add(kv("OS", os + " (" + System.getProperty("os.arch") + ")"));
        out.add(kv("Host/Board", safe(cs.getManufacturer()) + " " + safe(cs.getModel())));
        out.add(kv("Uptime Host", fmtDur(os.getSystemUptime())));
        out.add(kv("Server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion() + " | Java " + System.getProperty("java.version")));
        double[] tps = Bukkit.getTPS();
        out.add(kv("TPS (1m/5m/15m)", String.format(Locale.US, "%.2f / %.2f / %.2f", tps[0], tps[1], tps[2])));

        out.add(sec("Prosesor (CPU)"));
        out.add(kv("Model", safe(cid.getName())));
        out.add(kv("Vendor / Arch", safe(cid.getVendor()) + " | " + (cid.isCpu64bit() ? "64-bit" : "32-bit")));
        out.add(kv("Core / Thread", cpu.getPhysicalProcessorCount() + " core fisik / " + cpu.getLogicalProcessorCount() + " thread logis"));
        out.add(kv("Clock Base / Max", fmtHz(cid.getVendorFreq()) + " / " + fmtHz(cpu.getMaxFreq())));
        out.add(kv("Beban CPU Host", String.format(Locale.US, "%.1f%%", cpu.getSystemCpuLoadBetweenTicks(prev) * 100.0)));

        long tot = mem.getTotal(), used = tot - mem.getAvailable();
        out.add(sec("Memori (RAM & JVM)"));
        out.add(kv("RAM Mesin", fmtBytes(used) + " / " + fmtBytes(tot) + String.format(Locale.US, " (%.1f%%)", tot > 0 ? used * 100.0 / tot : 0.0)));
        out.add(kv("Swap Mesin", fmtBytes(mem.getVirtualMemory().getSwapUsed()) + " / " + fmtBytes(mem.getVirtualMemory().getSwapTotal())));
        List<PhysicalMemory> sticks = mem.getPhysicalMemory();
        if (sticks.isEmpty()) out.add(kv("Detail Modul RAM", "Tidak diekspos oleh hypervisor/container"));
        else for (int i = 0; i < sticks.size(); i++) {
            PhysicalMemory pm = sticks.get(i);
            out.add(kv("DIMM #" + (i + 1), fmtBytes(pm.getCapacity()) + " " + safe(pm.getMemoryType()) + " @ " + (pm.getClockSpeed() > 0 ? (pm.getClockSpeed() / 1_000_000L) + " MHz" : "N/A")));
        }
        Runtime rt = Runtime.getRuntime();
        out.add(kv("JVM Heap", fmtBytes(rt.totalMemory() - rt.freeMemory()) + " terpakai / " + fmtBytes(rt.totalMemory()) + " alokasi / " + fmtBytes(rt.maxMemory()) + " maks"));

        out.add(sec("Penyimpanan (Storage)"));
        for (OSFileStore fs : os.getFileSystem().getFileStores()) {
            if (!fs.getMount().startsWith("/etc/") && fs.getTotalSpace() > 0)
                out.add(kv(fs.getMount() + " (" + fs.getType() + ")", fmtBytes(fs.getTotalSpace() - fs.getUsableSpace()) + " / " + fmtBytes(fs.getTotalSpace()) + " (sisa " + fmtBytes(fs.getUsableSpace()) + ")"));
        }

        out.add(sec("Jaringan (Network)"));
        for (int i = 0; i < nics.size(); i++) {
            NetworkIF n = nics.get(i); n.updateAttributes();
            if (n.getIPv4addr().length == 0 && n.getIPv6addr().length == 0) continue;
            out.add(kv("Interface", n.getName() + " (" + safe(n.getDisplayName()) + ")"));
            out.add(kv("  IP", "v4=" + Arrays.toString(n.getIPv4addr()) + " | v6=" + Arrays.toString(n.getIPv6addr())));
            out.add(kv("  Link Speed", n.getSpeed() > 0 ? (n.getSpeed() / 1_000_000L) + " Mbps" : "Tidak diketahui"));
            out.add(kv("  Traffic 1s", "RX " + fmtBytes(Math.max(0L, n.getBytesRecv() - rx0[i])) + "/s | TX " + fmtBytes(Math.max(0L, n.getBytesSent() - tx0[i])) + "/s"));
            out.add(kv("  Total RX/TX", fmtBytes(n.getBytesRecv()) + " / " + fmtBytes(n.getBytesSent())));
        }
        out.add(ChatColor.DARK_GRAY + "========================================");
        return out;
    }

    private String machineType(ComputerSystem cs) {
        String dmi = (safe(cs.getManufacturer()) + " " + safe(cs.getModel())).toLowerCase(Locale.ROOT);
    }
