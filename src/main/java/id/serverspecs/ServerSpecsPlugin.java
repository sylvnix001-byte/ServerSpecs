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
    private static final String LOOKUP_URL = "https://ipinfo.io";
    private static final String SPEED_BASE = "https://cloudflare.com";
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Override
    public void onEnable() {
        var cmd = getCommand("serverspecs");
        if (cmd != null) cmd.setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String l, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("speedtest")) {
            if (!running.compareAndSet(false, true)) {
                s.sendMessage(ChatColor.RED + "Speedtest sedang berjalan.");
                return true;
            }
            s.sendMessage(ChatColor.YELLOW + "Menjalankan speedtest (ping, download 25 MB, upload 10 MB)...");
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try { send(s, runSpeedtest()); } finally { running.set(false); }
            });
            return true;
        }
        s.sendMessage(ChatColor.YELLOW + "Mengambil data spesifikasi mesin & provider...");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> send(s, collectSpecs()));
        return true;
    }

    private void send(CommandSender s, List<String> lines) {
        Bukkit.getScheduler().runTask(this, () -> lines.forEach(s::sendMessage));
    }

    private List<String> runSpeedtest() {
        List<String> out = new ArrayList<>();
        out.add(ChatColor.GOLD + "=== ServerSpecs 1.0 - Speedtest Internet Node ===");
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
            out.add(kv("Ping HTTP", ok > 0 ? String.format(Locale.US, "%.1f ms", (pingNs / (double) ok) / 1e6) : "Gagal"));

            long got = 0L, tDl = System.nanoTime();
            var dlResp = client.send(HttpRequest.newBuilder(URI.create(down + "?bytes=25000000")).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = dlResp.body()) {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) != -1; ) got += n;
            }
            double dlSec = Math.max(1L, System.nanoTime() - tDl) / 1e9;
            out.add(dlResp.statusCode() == 200 && got > 0 ? kv("Download", String.format(Locale.US, "%.2f Mbps (%.2f dtk)", (got * 8.0) / (dlSec * 1e6), dlSec)) : kv("Download", "HTTP " + dlResp.statusCode()));

            byte[] up = new byte[10_000_000];
            long tUl = System.nanoTime();
            var ulResp = client.send(HttpRequest.newBuilder(URI.create(SPEED_BASE + "/__up")).timeout(Duration.ofSeconds(30)).header("Content-Type", "application/octet-stream").POST(HttpRequest.BodyPublishers.ofByteArray(up)).build(), HttpResponse.BodyHandlers.discarding());
            double ulSec = Math.max(1L, System.nanoTime() - tUl) / 1e9;
            out.add(ulResp.statusCode() >= 200 && ulResp.statusCode() < 300 ? kv("Upload", String.format(Locale.US, "%.2f Mbps (%.2f dtk)", (up.length * 8.0) / (ulSec * 1e6), ulSec)) : kv("Upload", "HTTP " + ulResp.statusCode()));
        } catch (Exception e) { out.add(kv("Error", e.getClass().getSimpleName())); }
        return out;
    }

    private List<String> collectSpecs() {
        List<String> out = new ArrayList<>();
        SystemInfo si = new SystemInfo();
        var os = si.getOperatingSystem();
        var hal = si.getHardware();
        var cs = hal.getComputerSystem();
        var cpu = hal.getProcessor();
        var mem = hal.getMemory();
        long[] prev = cpu.getSystemCpuLoadTicks();
        List<NetworkIF> nics = hal.getNetworkIFs();
        long[] rx0 = new long[nics.size()], tx0 = new long[nics.size()];
        for (int i = 0; i < nics.size(); i++) { nics.get(i).updateAttributes(); rx0[i] = nics.get(i).getBytesRecv(); tx0[i] = nics.get(i).getBytesSent(); }
        try { Thread.sleep(1000L); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }

        out.add(ChatColor.GOLD + "=== ServerSpecs 1.0 - Spesifikasi Mesin Host ===");
        out.add(kv("Tipe Mesin", machineType(cs)));
        appendProvider(out);
        out.add(kv("OS", os + " (" + System.getProperty("os.arch") + ") | Uptime " + fmtDur(os.getSystemUptime())));
        out.add(kv("Host/Board", safe(cs.getManufacturer()) + " " + safe(cs.getModel())));
        double[] tps = Bukkit.getTPS();
        out.add(kv("Server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion() + " | Java " + System.getProperty("java.version") + String.format(Locale.US, " | TPS %.2f/%.2f/%.2f", tps[0], tps[1], tps[2])));
        out.add(kv("CPU", safe(cpu.getProcessorIdentifier().getName()) + " (" + cpu.getPhysicalProcessorCount() + "C/" + cpu.getLogicalProcessorCount() + "T, load " + String.format(Locale.US, "%.1f%%", cpu.getSystemCpuLoadBetweenTicks(prev) * 100.0) + ")"));
        Runtime rt = Runtime.getRuntime();
        out.add(kv("RAM Host", fmtBytes(mem.getTotal() - mem.getAvailable()) + " / " + fmtBytes(mem.getTotal()) + " | JVM " + fmtBytes(rt.totalMemory() - rt.freeMemory()) + "/" + fmtBytes(rt.maxMemory())));
        for (OSFileStore fs : os.getFileSystem().getFileStores())
            if (!fs.getMount().startsWith("/etc/") && fs.getTotalSpace() > 0)
                out.add(kv("Disk " + fs.getMount(), fmtBytes(fs.getTotalSpace() - fs.getUsableSpace()) + " / " + fmtBytes(fs.getTotalSpace())));
        for (int i = 0; i < nics.size(); i++) {
            NetworkIF n = nics.get(i); n.updateAttributes();
            if (n.getIPv4addr().length == 0 && n.getIPv6addr().length == 0) continue;
            out.add(kv("NIC " + n.getName(), Arrays.toString(n.getIPv4addr()) + " | Link " + (n.getSpeed() > 0 ? (n.getSpeed() / 1_000_000L) + " Mbps" : "N/A") + " | RX " + fmtBytes(Math.max(0L, n.getBytesRecv() - rx0[i])) + "/s TX " + fmtBytes(Math.max(0L, n.getBytesSent() - tx0[i])) + "/s"));
        }
        return out;
    }

    private String machineType(ComputerSystem cs) {
        String dmi = (safe(cs.getManufacturer()) + " " + safe(cs.getModel())).toLowerCase(Locale.ROOT);
        for (String k : new String[]{"qemu", "kvm", "vmware", "virtualbox", "xen", "hyper-v", "bochs", "bhyve", "openstack", "digitalocean", "vultr", "linode"})
            if (dmi.contains(k)) return "VPS / VM (" + k + ")";
        try {
            if (Files.exists(Path.of("/proc/cpuinfo")) && Files.readString(Path.of("/proc/cpuinfo")).toLowerCase(Locale.ROOT).contains("hypervisor")) return "VPS / VM (hypervisor flag)";
        } catch (Exception ignored) {}
        return "Kemungkinan Bare Metal";
    }

    private void appendProvider(List<String> out) {
        try {
            var c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
            var r = c.send(HttpRequest.newBuilder(URI.create(LOOKUP_URL)).timeout(Duration.ofSeconds(4)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) { out.add(kv("Provider", "HTTP " + r.statusCode())); return; }
            String b = r.body();
            out.add(kv("IP Publik", safe(jget(b, "ip")) + " | " + safe(jget(b, "org"))));
            out.add(kv("Lokasi IP", safe(jget(b, "city")) + ", " + safe(jget(b, "region")) + " (" + safe(jget(b, "country")) + ")"));
        } catch (Exception e) { out.add(kv("Provider", e.getClass().getSimpleName())); }
    }

    private String jget(String json, String k) {
        String q = String.valueOf((char) 34);
        Matcher m = Pattern.compile(q + Pattern.quote(k) + q + "\\s*:\\s*" + q + "([^" + q + "]*)" + q).matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private String kv(String k, String v) { return ChatColor.GRAY + " • " + ChatColor.WHITE + k + ": " + ChatColor.GREEN + v; }
    private String safe(String s) { return (s == null || s.isBlank()) ? "N/A" : s.trim(); }
    private String fmtDur(long s) { Duration d = Duration.ofSeconds(Math.max(0L, s)); return d.toDays() + "h " + d.toHoursPart() + "j " + d.toMinutesPart() + "m"; }
    private String fmtBytes(long b) { return b < 1048576L ? String.format(Locale.US, "%.1f KB", b / 1024.0) : String.format(Locale.US, "%.2f GB", b / 1073741824.0); }
}
