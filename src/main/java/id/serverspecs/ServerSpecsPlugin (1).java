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
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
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
        getLogger().info("ServerSpecs 1.0 enabled! Command: /specs | /specs speedtest");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("speedtest")) {
            if (!speedtestRunning.compareAndSet(false, true)) {
                sender.sendMessage(ChatColor.GRAY + "A speedtest is already running. Please wait until it finishes.");
                return true;
            }
            sender.sendMessage(ChatColor.GRAY + "Running node internet speedtest (ping, 25 MB download, 10 MB upload)...");
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try {
                    send(sender, runSpeedtest());
                } finally {
                    speedtestRunning.set(false);
                }
            });
            return true;
        }

        sender.sendMessage(ChatColor.GRAY + "Collecting host machine, network & provider specifications...");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> send(sender, collectSpecs()));
        return true;
    }

    private void send(CommandSender sender, List<String> lines) {
        Bukkit.getScheduler().runTask(this, () -> lines.forEach(sender::sendMessage));
    }

    private List<String> runSpeedtest() {
        List<String> out = new ArrayList<>();
        out.add(ChatColor.DARK_GRAY + "========================================");
        out.add(ChatColor.WHITE + "" + ChatColor.BOLD + "  ServerSpecs 1.0 " + ChatColor.GRAY + "- Node Internet Speedtest");
        out.add(ChatColor.DARK_GRAY + "========================================");

        try {
            // Detect the active local IPv4 & network interface used by the host machine
            String activeIface = detectActiveInterface();
            String localIpv4 = detectLocalIPv4();
            out.add(kv("Node Interface", activeIface + (localIpv4 != null ? " (" + localIpv4 + ")" : "")));

            // Use system/default HTTP client bound directly to the server's active network stack
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(6))
                    .build();
            String downBase = SPEED_BASE + "/__down";

            // Measure HTTP ping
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
                    : "Failed"));

            // Measure download speed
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
                    ? kv("Download", String.format(Locale.US, "%.2f Mbps (%.2f MB in %.2f s)",
                            (got * 8.0) / (dlSec * 1_000_000.0), got / 1_000_000.0, dlSec))
                    : kv("Download", "Failed (HTTP " + dlResp.statusCode() + ")"));

            // Measure upload speed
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
                    ? kv("Upload", String.format(Locale.US, "%.2f Mbps (%.2f MB in %.2f s)",
                            (up.length * 8.0) / (ulSec * 1_000_000.0), up.length / 1_000_000.0, ulSec))
                    : kv("Upload", "Failed (HTTP " + ulResp.statusCode() + ")"));

            // Show detected physical/virtual link speed of the host's active NIC
            long linkSpeedMbps = detectLinkSpeedMbps(activeIface);
            if (linkSpeedMbps > 0) {
                out.add(kv("Link Speed", linkSpeedMbps >= 1000
                        ? String.format(Locale.US, "%d Mbps (%.1f Gbps)", linkSpeedMbps, linkSpeedMbps / 1000.0)
                        : linkSpeedMbps + " Mbps"));
            }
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
        out.add(ChatColor.WHITE + "" + ChatColor.BOLD + "  ServerSpecs 1.0 " + ChatColor.GRAY + "- Host Machine Specs");
        out.add(ChatColor.DARK_GRAY + "========================================");
        out.add("");

        out.add(sec("Provider & Machine Type"));
        out.add(kv("Machine Type", machineType(cs)));
        appendProvider(out);
        String localIpv4 = detectLocalIPv4();
        if (localIpv4 != null) {
            out.add(kv("IPv4 Address (Local)", localIpv4));
        }
        out.add("");

        out.add(sec("System & Server"));
        out.add(kv("OS", os + " (" + System.getProperty("os.arch") + ")"));
        out.add(kv("Host/Board", safe(cs.getManufacturer()) + " " + safe(cs.getModel())));
        out.add(kv("Host Uptime", fmtDur(os.getSystemUptime())));
        out.add(kv("Server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion() + " | Java " + System.getProperty("java.version")));
        double[] tps = Bukkit.getTPS();
        out.add(kv("TPS (1m/5m/15m)", String.format(Locale.US, "%.2f / %.2f / %.2f", tps[0], tps[1], tps[2])));
        out.add("");

        out.add(sec("Processor (CPU)"));
        out.add(kv("Model", safe(cid.getName())));
        out.add(kv("Vendor / Arch", safe(cid.getVendor()) + " | " + (cid.isCpu64bit() ? "64-bit" : "32-bit")));
        out.add(kv("Cores / Threads", cpu.getPhysicalProcessorCount() + " physical cores / " + cpu.getLogicalProcessorCount() + " logical threads"));
        out.add(kv("Clock Base / Max", fmtHz(cid.getVendorFreq()) + " / " + fmtHz(cpu.getMaxFreq())));
        out.add(kv("Host CPU Load", String.format(Locale.US, "%.1f%%", cpu.getSystemCpuLoadBetweenTicks(prev) * 100.0)));
        out.add("");

        long tot = mem.getTotal();
        long used = tot - mem.getAvailable();
        out.add(sec("Memory (RAM & JVM)"));
        out.add(kv("Machine RAM", fmtBytes(used) + " / " + fmtBytes(tot)
                + String.format(Locale.US, " (%.1f%%)", tot > 0 ? used * 100.0 / tot : 0.0)));
        out.add(kv("Machine Swap", fmtBytes(mem.getVirtualMemory().getSwapUsed()) + " / " + fmtBytes(mem.getVirtualMemory().getSwapTotal())));
        List<PhysicalMemory> sticks = mem.getPhysicalMemory();
        if (sticks.isEmpty()) {
            out.add(kv("RAM Module Details", "Not exposed by hypervisor/container"));
        } else {
            for (int i = 0; i < sticks.size(); i++) {
                PhysicalMemory pm = sticks.get(i);
                String spd = pm.getClockSpeed() > 0 ? (pm.getClockSpeed() / 1_000_000L) + " MHz" : "N/A";
                out.add(kv("DIMM #" + (i + 1), fmtBytes(pm.getCapacity()) + " " + safe(pm.getMemoryType()) + " @ " + spd));
            }
        }
        Runtime rt = Runtime.getRuntime();
        out.add(kv("JVM Heap", fmtBytes(rt.totalMemory() - rt.freeMemory()) + " used / "
                + fmtBytes(rt.totalMemory()) + " allocated / " + fmtBytes(rt.maxMemory()) + " max"));
        out.add("");

        out.add(sec("Storage"));
        for (OSFileStore fs : os.getFileSystem().getFileStores()) {
            if (!fs.getMount().startsWith("/etc/") && fs.getTotalSpace() > 0) {
                out.add(kv(fs.getMount() + " (" + fs.getType() + ")",
                        fmtBytes(fs.getTotalSpace() - fs.getUsableSpace()) + " / "
                                + fmtBytes(fs.getTotalSpace()) + " (" + fmtBytes(fs.getUsableSpace()) + " free)"));
            }
        }
        out.add("");

        out.add(sec("Network"));
        boolean foundNic = false;
        for (int i = 0; i < nics.size(); i++) {
            NetworkIF n = nics.get(i);
            n.updateAttributes();
            if (n.getIPv4addr().length == 0 && n.getIPv6addr().length == 0) {
                continue;
            }
            foundNic = true;
            out.add(kv("Interface", n.getName() + " (" + safe(n.getDisplayName()) + ")"));
            out.add(kv("  IPv4", n.getIPv4addr().length > 0 ? String.join(", ", n.getIPv4addr()) : "None"));
            out.add(kv("  IPv6", n.getIPv6addr().length > 0 ? String.join(", ", n.getIPv6addr()) : "None"));
            out.add(kv("  Link Speed", n.getSpeed() > 0 ? (n.getSpeed() / 1_000_000L) + " Mbps" : "Unknown"));
            out.add(kv("  Traffic (1s)", "RX " + fmtBytes(Math.max(0L, n.getBytesRecv() - rx0[i]))
                    + "/s | TX " + fmtBytes(Math.max(0L, n.getBytesSent() - tx0[i])) + "/s"));
            out.add(kv("  Total RX/TX", fmtBytes(n.getBytesRecv()) + " / " + fmtBytes(n.getBytesSent())));
        }
        if (!foundNic) {
            out.add(kv("Interface", "No active IP interface detected"));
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
                return "VPS / Virtual Machine (detected: " + k + ")";
            }
        }
        try {
            Path cpuinfo = Path.of("/proc/cpuinfo");
            if (Files.exists(cpuinfo) && Files.readString(cpuinfo).toLowerCase(Locale.ROOT).contains("hypervisor")) {
                return "VPS / Virtual Machine (hypervisor CPU flag active)";
            }
        } catch (Exception ignored) {
        }
        return "Likely Bare Metal";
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
            String publicIp = safe(jget(b, "ip"));
            out.add(kv("Node Public IP", publicIp));
            out.add(kv("IPv4 Address (Public)", isIPv4(publicIp) ? publicIp : "N/A"));
            out.add(kv("ASN / Provider", safe(jget(b, "org"))));
            String h = jget(b, "hostname");
            if (h != null && !h.isBlank()) {
                out.add(kv("Reverse DNS", h));
            }
            out.add(kv("IP Location", safe(jget(b, "city")) + ", " + safe(jget(b, "region")) + " (" + safe(jget(b, "country")) + ")"));
        } catch (Exception e) {
            out.add(kv("Provider / ASN", e.getClass().getSimpleName()));
        }
    }

    private boolean isIPv4(String ip) {
        return ip != null && ip.matches("^(\\d{1,3}\\.){3}\\d{1,3}$");
    }

    private String detectActiveInterface() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface nif : Collections.list(ifaces)) {
                if (nif.isLoopback() || !nif.isUp()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return nif.getName();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "Unknown";
    }

    private String detectLocalIPv4() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface nif : Collections.list(ifaces)) {
                if (nif.isLoopback() || !nif.isUp()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private long detectLinkSpeedMbps(String ifaceName) {
        try {
            SystemInfo si = new SystemInfo();
            for (NetworkIF n : si.getHardware().getNetworkIFs()) {
                n.updateAttributes();
                if (n.getName().equalsIgnoreCase(ifaceName) && n.getSpeed() > 0) {
                    return n.getSpeed() / 1_000_000L;
                }
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private String jget(String json, String k) {
        String q = String.valueOf((char) 34);
        Matcher m = Pattern.compile(q + Pattern.quote(k) + q + "\\s*:\\s*" + q + "([^" + q + "]*)" + q).matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private String sec(String t) {
        return ChatColor.WHITE + "" + ChatColor.BOLD + "[" + t + "]";
    }

    private String kv(String k, String v) {
        return ChatColor.DARK_GRAY + " • " + ChatColor.GRAY + k + ": " + ChatColor.GRAY + v;
    }

    private String safe(String s) {
        return (s == null || s.isBlank()) ? "Unknown" : s.trim();
    }

    private String fmtHz(long hz) {
        return hz <= 0 ? "N/A" : String.format(Locale.US, "%.2f GHz", hz / 1_000_000_000.0);
    }

    private String fmtDur(long s) {
        Duration d = Duration.ofSeconds(Math.max(0L, s));
        return d.toDays() + "d " + d.toHoursPart() + "h " + d.toMinutesPart() + "m";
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
