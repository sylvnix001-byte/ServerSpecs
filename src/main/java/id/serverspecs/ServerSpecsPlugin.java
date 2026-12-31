package id.serverspecs;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.java.JavaPlugin;
import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.GlobalMemory;
import oshi.hardware.HardwareAbstractionLayer;
import oshi.software.os.OSFileStore;
import oshi.software.os.OperatingSystem;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ServerSpecsPlugin extends JavaPlugin implements CommandExecutor, TabCompleter {

    private static final DecimalFormat DF = new DecimalFormat("0.00");
    private final AtomicBoolean speedtestRunning = new AtomicBoolean(false);
    private SystemInfo systemInfo;

    @Override
    public void onEnable() {
        this.systemInfo = new SystemInfo();
        if (getCommand("serverspecs") != null) {
            getCommand("serverspecs").setExecutor(this);
            getCommand("serverspecs").setTabCompleter(this);
        }
        getLogger().info("ServerSpecs v1.2 enabled.");
    }

    @Override
    public void onDisable() {
        getLogger().info("ServerSpecs v1.2 disabled.");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("serverspecs.use")) {
            sender.sendMessage(gray("You do not have permission to use this command."));
            return true;
        }

        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "all";

        switch (sub) {
            case "speedtest", "st" -> runSpeedtest(sender);
            case "net", "network" -> runNetworkInfo(sender);
            case "help" -> sendHelp(sender, label);
            default -> runFullSpecs(sender);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> options = Arrays.asList("all", "net", "speedtest", "help");
            List<String> matches = new ArrayList<>();
            String prefix = args[0].toLowerCase(Locale.ROOT);
            for (String opt : options) {
                if (opt.startsWith(prefix)) {
                    matches.add(opt);
                }
            }
            return matches;
        }
        return Collections.emptyList();
    }

    private void sendHelp(CommandSender sender, String label) {
        sender.sendMessage(header("ServerSpecs v1.2 Commands"));
        sender.sendMessage(line("/" + label, "Show full server specs, VPS provider & network"));
        sender.sendMessage(line("/" + label + " net", "Show detailed network, IPv4 & VPS/ISP origin"));
        sender.sendMessage(line("/" + label + " speedtest", "Run accurate async speedtest (Cloudflare)"));
        sender.sendMessage(line("/" + label + " help", "Show this command list"));
    }

    private void runFullSpecs(CommandSender sender) {
        sender.sendMessage(gray("Gathering server diagnostics..."));
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            HardwareAbstractionLayer hal = systemInfo.getHardware();
            OperatingSystem os = systemInfo.getOperatingSystem();
            CentralProcessor cpu = hal.getProcessor();
            GlobalMemory memory = hal.getMemory();

            long totalMem = memory.getTotal();
            long usedMem = totalMem - memory.getAvailable();

            Runtime rt = Runtime.getRuntime();
            long jvmMax = rt.maxMemory();
            long jvmUsed = rt.totalMemory() - rt.freeMemory();

            long totalDisk = 0;
            long usedDisk = 0;
            Set<String> seenMounts = new HashSet<>();
            for (OSFileStore store : os.getFileSystem().getFileStores()) {
                String type = store.getType() != null ? store.getType().toLowerCase(Locale.ROOT) : "";
                // Skip virtual/memory filesystems common in Linux/Docker/Pterodactyl
                if (type.equals("tmpfs") || type.equals("devtmpfs") || type.equals("overlay")
                        || type.equals("squashfs") || type.equals("proc") || type.equals("sysfs")) {
                    continue;
                }
                String key = (store.getUUID() != null && !store.getUUID().isBlank())
                        ? store.getUUID()
                        : store.getMount();
                if (!seenMounts.add(key)) {
                    continue;
                }
                long total = store.getTotalSpace();
                if (total <= 0) continue;
                totalDisk += total;
                usedDisk += Math.max(0, total - store.getUsableSpace());
            }

            NetworkMeta meta = fetchNetworkMeta();
            String localIpv4 = getLocalIpv4();
            String vpsOrigin = detectProvider(meta, hal.getComputerSystem().getManufacturer(), hal.getComputerSystem().getModel());

            List<String> out = new ArrayList<>();
            out.add(header("ServerSpecs v1.2"));
            out.add(section("System & Host"));
            out.add(line("OS", os.toString()));
            out.add(line("Provider / Origin", vpsOrigin));
            out.add(line("Hardware Model", safe(hal.getComputerSystem().getManufacturer()) + " " + safe(hal.getComputerSystem().getModel())));
            out.add(line("Java / JVM", System.getProperty("java.version") + " (" + System.getProperty("java.vm.name") + ")"));

            out.add(section("CPU & Memory"));
            out.add(line("CPU", cpu.getProcessorIdentifier().getName().trim()));
            out.add(line("Cores / Threads", cpu.getPhysicalProcessorCount() + "C / " + cpu.getLogicalProcessorCount() + "T"));
            out.add(line("System RAM", formatBytes(usedMem) + " / " + formatBytes(totalMem)));
            out.add(line("JVM Heap", formatBytes(jvmUsed) + " / " + formatBytes(jvmMax)));
            out.add(line("Disk Usage", formatBytes(usedDisk) + " / " + formatBytes(totalDisk)));

            out.add(section("Network & Origin"));
            out.add(line("Local IPv4", localIpv4));
            out.add(line("Public IPv4", meta.publicIp));
            out.add(line("ISP / Org", meta.org));
            out.add(line("ASN", meta.asn));
            out.add(line("Location", meta.location));
            out.add(footer());

            sendLines(sender, out);
        });
    }

    private void runNetworkInfo(CommandSender sender) {
        sender.sendMessage(gray("Fetching network & VPS origin metadata..."));
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            HardwareAbstractionLayer hal = systemInfo.getHardware();
            NetworkMeta meta = fetchNetworkMeta();
            String localIpv4 = getLocalIpv4();
            String vpsOrigin = detectProvider(meta, hal.getComputerSystem().getManufacturer(), hal.getComputerSystem().getModel());

            List<String> out = new ArrayList<>();
            out.add(header("Network & VPS Origin"));
            out.add(line("Provider / Origin", vpsOrigin));
            out.add(line("Local IPv4", localIpv4));
            out.add(line("Public IPv4", meta.publicIp));
            out.add(line("ISP / Org", meta.org));
            out.add(line("ASN", meta.asn));
            out.add(line("Location", meta.location));
            out.add(line("Hostname", getHostname()));
            out.add(footer());

            sendLines(sender, out);
        });
    }

    private void runSpeedtest(CommandSender sender) {
        if (!speedtestRunning.compareAndSet(false, true)) {
            sender.sendMessage(gray("A speedtest is already running. Please wait..."));
            return;
        }

        sender.sendMessage(gray("Starting accurate server speedtest (Cloudflare Edge)..."));
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                // Latency measurement (3 samples, take minimum)
                double latencyMs = measureLatencyMs("https://speed.cloudflare.com/__down?bytes=0", 3);

                // Download test: 15 MB payload, skipping first 300ms for TCP slow-start warmup
                double downloadMbps = measureDownloadMbps("https://speed.cloudflare.com/__down?bytes=15000000");

                // Upload test: 4 MB payload with non-zero pattern
                double uploadMbps = measureUploadMbps("https://speed.cloudflare.com/__up", 4_000_000);

                NetworkMeta meta = fetchNetworkMeta();

                List<String> out = new ArrayList<>();
                out.add(header("Server Speedtest Result"));
                out.add(line("Edge / Target", "Cloudflare Global Network"));
                out.add(line("Server IPv4", meta.publicIp));
                out.add(line("ISP / Provider", meta.org));
                out.add(line("Latency (Ping)", DF.format(latencyMs) + " ms"));
                out.add(line("Download", DF.format(downloadMbps) + " Mbps"));
                out.add(line("Upload", DF.format(uploadMbps) + " Mbps"));
                out.add(footer());

                sendLines(sender, out);
            } catch (Exception e) {
                sendLines(sender, Collections.singletonList(gray("Speedtest failed: " + e.getMessage())));
            } finally {
                speedtestRunning.set(false);
            }
        });
    }

    private double measureLatencyMs(String targetUrl, int samples) throws Exception {
        double best = Double.MAX_VALUE;
        for (int i = 0; i < samples; i++) {
            HttpURLConnection conn = null;
            try {
                long start = System.nanoTime();
                conn = openConnection(targetUrl, "GET", 6000, 6000);
                try (InputStream is = conn.getInputStream()) {
                    is.read();
                }
                long elapsed = System.nanoTime() - start;
                double ms = elapsed / 1_000_000.0;
                if (ms < best) {
                    best = ms;
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return best == Double.MAX_VALUE ? 0.0 : best;
    }

    private double measureDownloadMbps(String targetUrl) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = openConnection(targetUrl, "GET", 8000, 15000);
            byte[] buffer = new byte[64 * 1024];
            long totalBytes = 0;
            long startNanos = System.nanoTime();
            long measureStartNanos = startNanos;
            long measuredBytes = 0;
            boolean warmupDone = false;

            try (InputStream is = new BufferedInputStream(conn.getInputStream(), 64 * 1024)) {
                int read;
                while ((read = is.read(buffer)) != -1) {
                    totalBytes += read;
                    long now = System.nanoTime();
                    if (!warmupDone && (now - startNanos) >= 300_000_000L) {
                        warmupDone = true;
                        measureStartNanos = now;
                        measuredBytes = 0;
                    } else if (warmupDone) {
                        measuredBytes += read;
                    }
                }
            }

            double seconds;
            long bytesUsed;
            if (warmupDone && measuredBytes > 0) {
                seconds = (System.nanoTime() - measureStartNanos) / 1_000_000_000.0;
                bytesUsed = measuredBytes;
            } else {
                seconds = (System.nanoTime() - startNanos) / 1_000_000_000.0;
                bytesUsed = totalBytes;
            }

            if (seconds <= 0.001) return 0.0;
            return (bytesUsed * 8.0) / (seconds * 1_000_000.0);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private double measureUploadMbps(String targetUrl, int totalBytes) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = openConnection(targetUrl, "POST", 8000, 20000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(totalBytes);
            conn.setRequestProperty("Content-Type", "application/octet-stream");

            byte[] chunk = new byte[64 * 1024];
            for (int i = 0; i < chunk.length; i++) {
                chunk[i] = (byte) ((i * 31 + 17) & 0xFF);
            }

            long sent = 0;
            long startNanos = System.nanoTime();

            try (OutputStream os = conn.getOutputStream()) {
                while (sent < totalBytes) {
                    int toWrite = (int) Math.min(chunk.length, totalBytes - sent);
                    os.write(chunk, 0, toWrite);
                    sent += toWrite;
                }
                os.flush();
            }

            conn.getResponseCode();
            double seconds = (System.nanoTime() - startNanos) / 1_000_000_000.0;
            if (seconds <= 0.001) return 0.0;
            return (sent * 8.0) / (seconds * 1_000_000.0);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private NetworkMeta fetchNetworkMeta() {
        try {
            String json = httpGet("https://ipinfo.io/json");
            String ip = extractJson(json, "ip");
            String orgRaw = extractJson(json, "org");
            String city = extractJson(json, "city");
            String country = extractJson(json, "country");

            String asn = "Unknown";
            String org = orgRaw;
            if (orgRaw.startsWith("AS") && orgRaw.contains(" ")) {
                int idx = orgRaw.indexOf(' ');
                asn = orgRaw.substring(0, idx);
                org = orgRaw.substring(idx + 1).trim();
            }
            String location = (city.isEmpty() ? "Unknown" : city) + (country.isEmpty() ? "" : ", " + country);
            if (!ip.isEmpty()) {
                return new NetworkMeta(ip, org.isEmpty() ? "Unknown" : org, asn, location);
            }
        } catch (Exception ignored) {
        }

        try {
            String json = httpGet("http://ip-api.com/json/?fields=query,org,isp,as,city,countryCode");
            String ip = extractJson(json, "query");
            String org = extractJson(json, "org");
            if (org.isEmpty()) org = extractJson(json, "isp");
            String asField = extractJson(json, "as");
            String asn = asField.contains(" ") ? asField.substring(0, asField.indexOf(' ')) : asField;
            String city = extractJson(json, "city");
            String cc = extractJson(json, "countryCode");
            String location = (city.isEmpty() ? "Unknown" : city) + (cc.isEmpty() ? "" : ", " + cc);
            if (!ip.isEmpty()) {
                return new NetworkMeta(ip, org.isEmpty() ? "Unknown" : org, asn.isEmpty() ? "Unknown" : asn, location);
            }
        } catch (Exception ignored) {
        }

        return new NetworkMeta("Unavailable", "Unknown", "Unknown", "Unknown");
    }

    private String detectProvider(NetworkMeta meta, String manufacturer, String model) {
        String combined = (meta.org + " " + meta.asn + " " + safe(manufacturer) + " " + safe(model)).toLowerCase(Locale.ROOT);

        if (combined.contains("digitalocean") || combined.contains("as14061")) return "DigitalOcean (DO)";
        if (combined.contains("amazon") || combined.contains("aws") || combined.contains("ec2")) return "Amazon Web Services (AWS)";
        if (combined.contains("google") || combined.contains("gcp")) return "Google Cloud (GCP)";
        if (combined.contains("microsoft") || combined.contains("azure")) return "Microsoft Azure";
        if (combined.contains("oracle")) return "Oracle Cloud (OCI)";
        if (combined.contains("hetzner")) return "Hetzner";
        if (combined.contains("ovh")) return "OVHcloud";
        if (combined.contains("linode") || combined.contains("akamai")) return "Linode / Akamai";
        if (combined.contains("vultr") || combined.contains("choopa")) return "Vultr";
        if (combined.contains("contabo")) return "Contabo";
        if (combined.contains("alibaba") || combined.contains("aliyun")) return "Alibaba Cloud";
        if (combined.contains("tencent")) return "Tencent Cloud";
        if (combined.contains("biznet")) return "Biznet Gio / Biznet";
        if (combined.contains("idcloudhost")) return "IDCloudHost";
        if (combined.contains("telkom") || combined.contains("indihome")) return "Telkom / IndiHome";

        if (!meta.org.equalsIgnoreCase("Unknown")) {
            return meta.org + " (" + meta.asn + ")";
        }
        return safe(manufacturer) + " " + safe(model);
    }

    private String getLocalIpv4() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (iface.isLoopback() || !iface.isUp()) continue;
                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress() + " (" + iface.getName() + ")";
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "Unavailable";
    }

    private String getHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "Unknown";
        }
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = openConnection(urlStr, "GET", 5000, 5000);
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                return sb.toString();
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private HttpURLConnection openConnection(String urlStr, String method, int connectTimeout, int readTimeout) throws Exception {
        URL url = URI.create(urlStr).toURL();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(connectTimeout);
        conn.setReadTimeout(readTimeout);
        conn.setUseCaches(false);
        conn.setRequestProperty("User-Agent", "ServerSpecs/1.2");
        return conn;
    }

    private String extractJson(String json, String key) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\s*:\s*\"((?:\\.|[^\"\\])*)\"");
        Matcher m = p.matcher(json);
        return m.find() ? m.group(1).replace("\"", """) : "";
    }

    private String formatBytes(long bytes) {
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 1.0) return DF.format(gb) + " GB";
        double mb = bytes / (1024.0 * 1024.0);
        return DF.format(mb) + " MB";
    }

    private String safe(String s) {
        return (s == null || s.isBlank()) ? "Unknown" : s.trim();
    }

    private void sendLines(CommandSender sender, List<String> lines) {
        Bukkit.getScheduler().runTask(this, () -> {
            for (String l : lines) {
                sender.sendMessage(l);
            }
        });
    }

    private String header(String title) {
        return ChatColor.DARK_GRAY + "---------------- " + ChatColor.GRAY + title + ChatColor.DARK_GRAY + " ----------------";
    }

    private String section(String title) {
        return ChatColor.DARK_GRAY + "» " + ChatColor.GRAY + title;
    }

    private String line(String label, String value) {
        return ChatColor.GRAY + "  " + label + ChatColor.DARK_GRAY + ": " + ChatColor.WHITE + value;
    }

    private String gray(String msg) {
        return ChatColor.GRAY + msg;
    }

    private String footer() {
        return ChatColor.DARK_GRAY + "--------------------------------------------";
    }

    private record NetworkMeta(String publicIp, String org, String asn, String location) {}
}
