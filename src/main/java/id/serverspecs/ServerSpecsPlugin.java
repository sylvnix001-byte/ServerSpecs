package id.serverspecs;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import oshi.SystemInfo;
import oshi.hardware.*;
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
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ServerSpecsPlugin extends JavaPlugin implements CommandExecutor {
    private static final String LOOKUP_URL = "https" + "://ipinfo.io" + "/json";
    private static final String SPEED_BASE = "https" + "://https://cloudflare.com";
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Override
    public void onEnable() {
        var cmd = getCommand("serverspecs");
        if (cmd != null) cmd.setExecutor(this);
        getLogger().info("ServerSpecs 1.0 aktif! Gunakan /specs atau /specs speedtest.");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("speedtest")) {
            if (!running.compareAndSet(false, true)) {
                sender.sendMessage(ChatColor.RED + "Speedtest sedang berjalan, tunggu sebentar.");
                return true;
            }
            sender.sendMessage(ChatColor.YELLOW + "Menjalankan speedtest (ping, download 25 MB, upload 10 MB)...");
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try { send(sender, runSpeedtest()); } finally { running.set(false); }
            });
            return true;
        }
        sender.sendMessage(ChatColor.YELLOW + "Mengambil data spesifikasi mesin, jaringan & provider (~1-2 detik)...");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> send(sender, collectSpecs()));
        return true;
    }

    private void send(CommandSender sender, List<String> lines) {
        Bukkit.getScheduler().runTask(this, () -> lines.forEach(sender::sendMessage));
    }

    private List<String> runSpeedtest() {
        List<String> out = new ArrayList<>();
        out.add(ChatColor.GOLD + "" + ChatColor.BOLD + "=== ServerSpecs 1.0 - Speedtest Internet Node ===");
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
            String downBase = SPEED_BASE + "/__down";
            long pingNs = 0L;
            int ok = 0;
            for (int i = 0; i < 3; i++) {
                long t0 = System.nanoTime();
                var r = client.send(HttpRequest.newBuilder(URI.create(downBase + "?bytes=0")).timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.discarding());
                if (r.statusCode() >= 200 && r.statusCode() < 400) { pingNs += System.nanoTime() - t0; ok++; }
            }
            out.add(kv("Ping HTTP", ok > 0 ? String.format(Locale.US, "%.1f ms", (pingNs / (double) ok) / 1e6) : "Gagal"));

            long dlBytes = 25_000_000L, got = 0L, tDl = System.nanoTime();
            var dlResp = client.send(HttpRequest.newBuilder(URI.create(downBase + "?bytes=" + dlBytes)).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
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
        } catch (Exception e) {
            out.add(kv("Error", e.getClass().getSimpleName()));
        }
        return out;
    }

    private List<String> collectSpecs() {
        List<String> out = new ArrayList<>();
        SystemInfo si = new SystemInfo();
        OperatingSystem os = si.getOperatingSystem();
        HardwareAbstractionLayer hal = si.getHardware();
        ComputerSystem cs = hal.getComputerSystem();
        CentralProcessor cpu = hal.getProcessor();
        GlobalMemory mem = hal.getMemory();
        long[] prev = cpu.getSystemCpuLoadTicks();
        List<NetworkIF> nics = hal.getNetworkIFs();
        long[] rx0 = new long[nics.size()], tx0 = new long[nics.size()];
        for (int i = 0; i < nics.size(); i++) { nics.get(i).updateAttributes(); rx0[i] = nics.get(i).getBytesRecv(); tx0[i] = nics.get(i).getBytesSent(); }
        try { Thread.sleep(1000L); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        double load = cpu.getSystemCpuLoadBetweenTicks(prev) * 100.0;

        out.add(ChatColor.GOLD + "" + ChatColor.BOLD + "=== ServerSpecs 1.0 - Spesifikasi Mesin Host ===");
        out.add(kv("Tipe Mesin", machineType(cs)));
        appendProvider(out);
        out.add(kv("OS", os + " (" + System.getProperty("os.arch") + ") | Uptime " + fmtDur(os.getSystemUptime())));
        out.add(kv("Host/Board", safe(cs.getManufacturer()) + " " + safe(cs.getModel())));
        double[] tps = Bukkit.getTPS();
        out.add(kv("Server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion() + " | Java " + System.getProperty("java.version") + String.format(Locale.US, " | TPS %.2f/%.2f/%.2f", tps[0], tps[1], tps[2])));
        var cid = cpu.getProcessorIdentifier();
        out.add(kv("CPU", safe(cid.getName()) + " (" + cpu.getPhysicalProcessorCount() + "C/" + cpu.getLogicalProcessorCount() + "T, load " + String.format(Locale.US, "%.1f%%", load) + ")"));
        long tot = mem.getTotal(), used = tot - mem.getAvailable();
        Runtime rt = Runtime.getRuntime();
        out.add(kv("RAM Host", fmtBytes(used) + " / " + fmtBytes(tot) + " | JVM " + fmtBytes(rt.totalMemory() - rt.freeMemory()) + "/" + fmtBytes(rt.maxMemory())));
        for (OSFileStore s : os.getFileSystem().getFileStores()) {
            if (!s.getMount().startsWith("/etc/") && s.getTotalSpace() > 0)
                out.add(kv("Disk " + s.getMount(), fmtBytes(s.getTotalSpace() - s.getUsableSpace()) + " / " + fmtBytes(s.getTotalSpace())));
        }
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
            if (Files.exists(Path.of("/proc/cpuinfo")) && Files.readString(Path.of("/proc/cpuinfo")).toLowerCase(Locale.ROOT).contains("hypervisor"))
                return "VPS / VM (hypervisor flag)";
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
    private String fmtBytes(long b) {
        if (b < 1024L) return b + " B";
        String[] u = {"KB", "MB", "GB", "TB"};
