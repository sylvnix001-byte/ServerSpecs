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

    private static final String LOOKUP_URL = "https://ipinfo.io/json";
    private static final String SPEED_BASE = "https://speed.cloudflare.com";
    private static final long DOWNLOAD_BYTES = 25_000_000L;
    private static final int UPLOAD_BYTES = 10_000_000;

    private final AtomicBoolean speedtestRunning = new AtomicBoolean(false);

    @Override
    public void onEnable() {
        var cmd = getCommand("serverspecs");
        if (cmd != null) {
            cmd.setExecutor(this);
        }
        getLogger().info("ServerSpecs 1.0 aktif! Command: /specs | /specs speedtest");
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
                    send(sender, runSpeedtest());
                } finally {
                    speedtestRunning.set(false);
                }
            });
            return true;
        }

        sender.sendMessage(ChatColor.YELLOW + "Mengambil data spesifikasi lengkap mesin, jaringan & provider...");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> send(sender, collectSpecs()));
        return true;
    }

    private void send(CommandSender sender, List<String> lines) {
        Bukkit.getScheduler().runTask(this, () -> lines.forEach(sender::sendMessage));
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
            String downBase = SPEED_BASE + "/__down";

            long pingNs = 0L;
            int pingOk = 0;
            for (int i = 0; i < 3; i++) {
                long t0 = System.nanoTime();
                HttpRequest pingReq = HttpRequest.newBuilder(URI.create(downBase + "?bytes=0"))
                        .timeout(Duration.ofSeconds(5))
                        .GET()
                        .build();
                HttpResponse<Void> pingResp = client.send(pingReq, HttpResponse.BodyHandlers.discarding());
                long elapsed = System.nanoTime() - t0;
                if (pingResp.statusCode() >= 200 && pingResp.statusCode() < 400) {
                    pingNs += elapsed;
                    pingOk++;
                }
            }
            out.add(kv("Ping HTTP (Cloudflare)", pingOk > 0
                    ? String.format(Locale.US, "%.1f ms", (pingNs / (double) pingOk) / 1_000_000.0)
                    : "Gagal"));

            long got = 0L;
            long tDl = System.nanoTime();
            HttpRequest downReq = HttpRequest.newBuilder(URI.create(downBase + "?bytes=" + DOWNLOAD_BYTES))
                    .timeout(Duration.ofSeconds(30))
                    .GET()
                    .build();
            HttpResponse<InputStream> dlResp = client.send(downReq, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = dlResp.body()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    got += n;
                }
            }
            double dlSec = Math.max(1L, System.nanoTime() - tDl) / 1_000_000_000.0;
            out.add(dlResp.statusCode() == 200 && got > 0
                    ? kv("Download", String.format(Locale.US, "%.2f Mbps (%.2f MB dalam %.2f dtk)",
                            (got * 8.0) / (dlSec * 1_000_000.0), got / 1_000_000.0, dlSec))
                    : kv("Download", "Gagal (HTTP " + dlResp.statusCode() + ")"));

            byte[] up = new byte[UPLOAD_BYTES];
            long tUl = System.nanoTime();
            HttpRequest upReq = HttpRequest.newBuilder(URI.create(SPEED_BASE + "/__up"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(up))
                    .build();
            HttpResponse<Void> ulResp = client.send(upReq, HttpResponse.BodyHandlers.discarding());
            double ulSec = Math.max(1L, System.nanoTime() - tUl) / 1_000_000_000.0;
            out.add(ulResp.statusCode() >= 200 && ulResp.statusCode() < 300
                    ? kv("Upload", String.format(Locale.US, "%.2f Mbps (%.2f MB dalam %.2f dtk)",
                            (up.length * 8.0) / (ulSec * 1_000_000.0), up.length / 1_000_000.0, ulSec))
                    : kv("Upload", "Gagal (HTTP " + ulResp.statusCode() + ")"));
        } catch (Exception e) {
            out.add(kv("Error", e.getClass().getSimpleName()));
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
        CentralProcessor.ProcessorIdentifier cid = cpu.getProcessorIdentifier();
        GlobalMemory mem = hal.getMemory();

        long[] prev = cpu.getSystemCpuLoadTicks();
        List<NetworkIF> nics = hal.getNetworkIFs();
        long[] rx0 = new long[nics.size()];
        long[] tx0 = new long[nics.size()];
        for (int i = 0; i < nics.size(); i++) {
            nics.get(i).updateAttributes();
            rx0[i] = nics.get(i).getBytesRecv();
            tx0[i] = nics.get(i).getBytesSent();
        }
        try {
            Thread.sleep(1000L);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }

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

        long tot = mem.getTotal();
        long used = tot - mem.getAvailable();
        out.add(sec("Memori (RAM & JVM)"));
        out.add(kv("RAM Mesin", fmtBytes(used) + " / " + fmtBytes(tot)
                + String.format(Locale.US, " (%.1f%%)", tot > 0 ? used * 100.0 / tot : 0.0)));
        out.add(kv("Swap Mesin", fmtBytes(mem.getVirtualMemory().getSwapUsed()) + " / " + fmtBytes(mem.getVirtualMemory().getSwapTotal())));
        List<PhysicalMemory> sticks = mem.getPhysicalMemory();
        if (sticks.isEmpty()) {
            out.add(kv("Detail Modul RAM", "Tidak diekspos oleh hypervisor/container"));
        } else {
            for (int i = 0; i < sticks.size(); i++) {
                PhysicalMemory pm = sticks.get(i);
                String spd = pm.getClockSpeed() > 0 ? (pm.getClockSpeed() / 1_000_000L) + " MHz" : "N/A";
                out.add(kv("DIMM #" + (i + 1), fmtBytes(pm.getCapacity()) + " " + safe(pm.getMemoryType()) + " @ " + spd));
            }
        }
        Runtime rt = Runtime.getRuntime();
        out.add(kv("JVM Heap", fmtBytes(rt.totalMemory() - rt.freeMemory()) + " terpakai / "
                + fmtBytes(rt.totalMemory()) + " alokasi / " + fmtBytes(rt.maxMemory()) + " maks"));

        out.add(sec("Penyimpanan (Storage)"));
        for (OSFileStore fs : os.getFileSystem().getFileStores()) {
            if (!fs.getMount().startsWith("/etc/") && fs.getTotalSpace() > 0) {
                out.add(kv(fs.getMount() + " (" + fs.getType() + ")",
                        fmtBytes(fs.getTotalSpace() - fs.getUsableSpace()) + " / "
                                + fmtBytes(fs.getTotalSpace()) + " (sisa " + fmtBytes(fs.getUsableSpace()) + ")"));
            }
        }

        out.add(sec("Jaringan (Network)"));
        boolean foundNic = false;
        for (int i = 0; i < nics.size(); i++) {
            NetworkIF n = nics.get(i);
            n.updateAttributes();
            if (n.getIPv4addr().length == 0 && n.getIPv6addr().length == 0) {
                continue;
            }
            foundNic = true;
            out.add(kv("Interface", n.getName() + " (" + safe(n.getDisplayName()) + ")"));
            out.add(kv("  IP", "v4=" + Arrays.toString(n.getIPv4addr()) + " | v6=" + Arrays.toString(n.getIPv6addr())));
            out.add(kv("  Link Speed", n.getSpeed() > 0 ? (n.getSpeed() / 1_000_000L) + " Mbps" : "Tidak diketahui"));
            out.add(kv("  Traffic 1s", "RX " + fmtBytes(Math.max(0L, n.getBytesRecv() - rx0[i]))
                    + "/s | TX " + fmtBytes(Math.max(0L, n.getBytesSent() - tx0[i])) + "/s"));
            out.add(kv("  Total RX/TX", fmtBytes(n.getBytesRecv()) + " / " + fmtBytes(n.getBytesSent())));
        }
        if (!foundNic) {
            out.add(kv("Interface", "Tidak ada interface IP aktif yang terdeteksi"));
        }

        out.add(ChatColor.DARK_GRAY + "========================================");
        return out;
    }

    private String machineType(ComputerSystem cs) {
        String dmi = (safe(cs.getManufacturer()) + " " + safe(cs.getModel())).toLowerCase(Locale.ROOT);
        String[] keywords = {
                "qemu", "kvm", "vmware", "virtualbox", "xen", "hyper-v",
                "bochs", "bhyve", "openstack", "digitalocean", "vultr", "linode"
        };
        for (String k : keywords) {
            if (dmi.contains(k)) {
                return "VPS / Virtual Machine (terdeteksi: " + k + ")";
            }
        }
        try {
            Path cpuinfo = Path.of("/proc/cpuinfo");
            if (Files.exists(cpuinfo) && Files.readString(cpuinfo).toLowerCase(Locale.ROOT).contains("hypervisor")) {
                return "VPS / Virtual Machine (flag CPU hypervisor aktif)";
            }
        } catch (Exception ignored) {
        }
        return "Kemungkinan Bare Metal";
    }

    private void appendProvider(List<String> out) {
        try {
            HttpClient c = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(4))
                    .build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(LOOKUP_URL))
                    .timeout(Duration.ofSeconds(4))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> r = c.send(req, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                out.add(kv("Provider / ASN", "HTTP " + r.statusCode()));
                return;
            }
            String b = r.body();
            out.add(kv("IP Publik Node", safe(jget(b, "ip"))));
            out.add(kv("ASN / Provider", safe(jget(b, "org"))));
            String h = jget(b, "hostname");
            if (h != null && !h.isBlank()) {
                out.add(kv("Reverse DNS", h));
            }
            out.add(kv("Lokasi IP", safe(jget(b, "city")) + ", " + safe(jget(b, "region")) + " (" + safe(jget(b, "country")) + ")"));
        } catch (Exception e) {
            out.add(kv("Provider / ASN", e.getClass().getSimpleName()));
        }
    }

    private String jget(String json, String k) {
        String q = String.valueOf((char) 34);
        Matcher m = Pattern.compile(q + Pattern.quote(k) + q + "\\s*:\\s*" + q + "([^" + q + "]*)" + q).matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private String sec(String t) {
        return ChatColor.AQUA + "" + ChatColor.BOLD + "\n[" + t + "]";
    }

    private String kv(String k, String v) {
        return ChatColor.GRAY + " • " + ChatColor.WHITE + k + ": " + ChatColor.GREEN + v;
    }

    private String safe(String s) {
        return (s == null || s.isBlank()) ? "Tidak diketahui" : s.trim();
    }

    private String fmtHz(long hz) {
        return hz <= 0 ? "N/A" : String.format(Locale.US, "%.2f GHz", hz / 1_000_000_000.0);
    }

    private String fmtDur(long s) {
        Duration d = Duration.ofSeconds(Math.max(0L, s));
        return d.toDays() + "h " + d.toHoursPart() + "j " + d.toMinutesPart() + "m";
    }

    private String fmtBytes(long b) {
        if (b < 1024L) {
            return b + " B";
        }
        String[] u = {"KB", "MB", "GB", "TB"};
        double v = b;
        int i = -1;
        while (v >= 1024.0 && i < u.length - 1) {
            v /= 1024.0;
            i++;
        }
        return String.format(Locale.US, "%.2f %s", v, u[i]);
    }
}
