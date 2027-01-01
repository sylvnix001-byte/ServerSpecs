package id.serverspecs.command;

import id.serverspecs.ServerSpecsPlugin;
import id.serverspecs.collector.HardwareCollector;
import id.serverspecs.collector.HardwareCollector.CpuSnapshot;
import id.serverspecs.collector.HardwareCollector.DiskDevice;
import id.serverspecs.collector.HardwareCollector.FileStoreInfo;
import id.serverspecs.collector.HardwareCollector.RamSnapshot;
import id.serverspecs.collector.HardwareCollector.RamStick;
import id.serverspecs.collector.HardwareCollector.StorageSnapshot;
import id.serverspecs.collector.HardwareCollector.SystemSnapshot;
import id.serverspecs.collector.MinecraftCollector;
import id.serverspecs.collector.MinecraftCollector.MinecraftSnapshot;
import id.serverspecs.collector.NetworkCollector;
import id.serverspecs.collector.NetworkCollector.ConnectivityProbe;
import id.serverspecs.collector.NetworkCollector.InterfaceInfo;
import id.serverspecs.collector.NetworkCollector.NetworkSnapshot;
import id.serverspecs.collector.NetworkCollector.PublicIpMeta;
import id.serverspecs.config.PluginConfig;
import id.serverspecs.speedtest.SpeedtestService;
import id.serverspecs.speedtest.SpeedtestService.SpeedtestResult;
import id.serverspecs.ui.ChatUi;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Handler command utama /serverspecs (alias: /specs, /spek).
 */
public final class ServerSpecsCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of(
            "cpu", "ram", "disk", "net", "mc", "speedtest", "all", "reload", "help"
    );

    private final ServerSpecsPlugin plugin;
    private final HardwareCollector hardware;
    private final NetworkCollector network;
    private final MinecraftCollector minecraft;
    private final SpeedtestService speedtest;

    public ServerSpecsCommand(ServerSpecsPlugin plugin,
                              HardwareCollector hardware,
                              NetworkCollector network,
                              MinecraftCollector minecraft,
                              SpeedtestService speedtest) {
        this.plugin = plugin;
        this.hardware = hardware;
        this.network = network;
        this.minecraft = minecraft;
        this.speedtest = speedtest;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender,
                             @NotNull Command command,
                             @NotNull String label,
                             @NotNull String[] args) {
        if (!sender.hasPermission("serverspecs.use")) {
            ChatUi.sendError(sender, "Kamu tidak memiliki izin (serverspecs.use) untuk perintah ini.");
            return true;
        }

        String sub = args.length == 0 ? "overview" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "overview", "info", "summary" -> handleOverview(sender, label);
            case "cpu" -> handleCpu(sender, label);
            case "ram", "mem", "memory" -> handleRam(sender, label);
            case "disk", "storage", "ssd", "hdd" -> handleDisk(sender, label);
            case "net", "network", "ip", "ipv4", "koneksi" -> {
                if (!sender.hasPermission("serverspecs.network")) {
                    ChatUi.sendError(sender, "Kamu tidak memiliki izin (serverspecs.network).");
                    return true;
                }
                handleNetwork(sender, label);
            }
            case "mc", "server", "tps", "jvm" -> handleMinecraft(sender, label);
            case "speedtest", "speed", "st" -> {
                if (!sender.hasPermission("serverspecs.speedtest")) {
                    ChatUi.sendError(sender, "Kamu tidak memiliki izin (serverspecs.speedtest).");
                    return true;
                }
                handleSpeedtest(sender, label);
            }
            case "all", "full" -> handleAll(sender, label);
            case "reload" -> handleReload(sender);
            case "help", "?" -> handleHelp(sender, label);
            default -> {
                ChatUi.sendWarn(sender, "Sub-perintah tidak dikenal: " + sub);
                handleHelp(sender, label);
            }
        }
        return true;
    }

    private void handleOverview(CommandSender sender, String label) {
        ChatUi.sendInfo(sender, "Mengumpulkan ringkasan spesifikasi server...");
        PluginConfig cfg = plugin.pluginConfig();
        boolean maskIp = shouldMaskIp(sender, cfg);

        plugin.asyncRunner().runGlobalSync(() -> {
            MinecraftSnapshot mc = minecraft.collect();
            plugin.asyncRunner().runAsync(() -> {
                SystemSnapshot sys = hardware.collectSystem();
                CpuSnapshot cpu = hardware.collectCpu();
                RamSnapshot ram = hardware.collectRam();
                StorageSnapshot storage = hardware.collectStorage();
                PublicIpMeta netMeta = network.fetchPublicIpMeta();

                List<Component> lines = new ArrayList<>();
                lines.add(Component.empty());
                lines.add(ChatUi.header("ServerSpecs", "v" + plugin.getDescription().getVersion()));
                lines.add(ChatUi.divider());

                lines.add(ChatUi.section("Sistem & Mesin Host"));
                lines.add(ChatUi.row("Lingkungan", sys.environmentType()));
                lines.add(ChatUi.row("OS / Kernel", sys.osName() + " (" + sys.arch() + ", " + sys.bitness() + "-bit)"));
                if (cfg.showHostname()) {
                    lines.add(ChatUi.row("Hostname", sys.hostname()));
                }
                lines.add(ChatUi.row("Model Host", combineNonEmpty(sys.hostManufacturer(), sys.hostModel())));
                lines.add(ChatUi.row("Uptime OS", ChatUi.formatDuration(sys.osUptimeSeconds())));

                lines.add(ChatUi.section("CPU & Memori"));
                lines.add(ChatUi.row("Prosesor", cpu.name()));
                lines.add(ChatUi.row("Core / Thread", cpu.physicalCores() + "C / " + cpu.logicalThreads() + "T"
                        + (cpu.maxFreqHz() > 0 ? " @ " + ChatUi.formatFreqHz(cpu.maxFreqHz()) : "")));
                if (cpu.loadPercent() >= 0) {
                    lines.add(ChatUi.row("Beban CPU", ChatUi.progressBar(cpu.loadPercent() / 100.0, cfg.barLength())));
                }
                lines.add(ChatUi.row("Jenis RAM", ram.primaryMemoryType()));
                if (ram.totalBytes() > 0) {
                    lines.add(ChatUi.row("RAM Sistem", Component.text(
                            ChatUi.formatBytes(ram.usedBytes()) + " / " + ChatUi.formatBytes(ram.totalBytes()) + " ",
                            ChatUi.VALUE)
                            .append(ChatUi.progressBar((double) ram.usedBytes() / ram.totalBytes(), cfg.barLength()))));
                }
                lines.add(ChatUi.row("JVM Heap", Component.text(
                        ChatUi.formatBytes(ram.jvmHeapUsed()) + " / " + ChatUi.formatBytes(ram.jvmHeapMax()) + " ",
                        ChatUi.VALUE)
                        .append(ChatUi.progressBar((double) ram.jvmHeapUsed() / Math.max(1L, ram.jvmHeapMax()), cfg.barLength()))));

                lines.add(ChatUi.section("Storage & Minecraft"));
                if (storage.totalCapacityBytes() > 0) {
                    String firstDiskType = storage.devices().isEmpty() ? "" : " [" + storage.devices().get(0).typeGuess() + "]";
                    lines.add(ChatUi.row("Disk Utama", Component.text(
                            ChatUi.formatBytes(storage.usedCapacityBytes()) + " / " + ChatUi.formatBytes(storage.totalCapacityBytes()) + firstDiskType + " ",
                            ChatUi.VALUE)
                            .append(ChatUi.progressBar((double) storage.usedCapacityBytes() / storage.totalCapacityBytes(), cfg.barLength()))));
                }
                lines.add(ChatUi.row("Server", mc.softwareName() + " " + mc.mcVersion() + " · Java " + ram.jvmVersion()));
                lines.add(ChatUi.row("TPS / MSPT", formatTpsMspt(mc)));
                lines.add(ChatUi.row("Pemain / Plugin", mc.onlinePlayers() + "/" + mc.maxPlayers()
                        + " · " + mc.enabledPlugins() + "/" + mc.totalPlugins() + " plugin"));

                lines.add(ChatUi.section("Koneksi & IPv4 Publik"));
                lines.add(ChatUi.row("IPv4 Publik", ChatUi.maskIp(netMeta.ipv4(), maskIp)));
                lines.add(ChatUi.row("Provider / ISP", netMeta.provider()
                        + (netMeta.asn().equals("Tidak tersedia") ? "" : " (" + netMeta.asn() + ")")));
                lines.add(ChatUi.row("Lokasi", netMeta.location() + " · " + netMeta.hostingFlag()));

                lines.add(ChatUi.divider());
                Component footer = ChatUi.navFooter(sender, label, "overview", cfg.clickableFooter());
                if (!footer.equals(Component.empty())) lines.add(footer);
                sendLines(sender, lines);
            });
        });
    }

    private void handleCpu(CommandSender sender, String label) {
        ChatUi.sendInfo(sender, "Membaca detail prosesor...");
        PluginConfig cfg = plugin.pluginConfig();
        plugin.asyncRunner().runAsync(() -> {
            CpuSnapshot cpu = hardware.collectCpu();
            List<Component> lines = new ArrayList<>();
            lines.add(Component.empty());
            lines.add(ChatUi.header("ServerSpecs", "Detail CPU"));
            lines.add(ChatUi.divider());
            lines.add(ChatUi.row("Model CPU", cpu.name()));
            lines.add(ChatUi.row("Vendor", cpu.vendor()));
            lines.add(ChatUi.row("Arsitektur Mikro", cpu.microArch()));
            lines.add(ChatUi.row("Socket / Core / Thread",
                    cpu.packages() + " Socket · " + cpu.physicalCores() + " Core · " + cpu.logicalThreads() + " Thread"));
            lines.add(ChatUi.row("Frekuensi Dasar", ChatUi.formatFreqHz(cpu.baseFreqHz())));
            lines.add(ChatUi.row("Frekuensi Maksimal", ChatUi.formatFreqHz(cpu.maxFreqHz())));
            lines.add(ChatUi.row("Frekuensi Rata-rata", ChatUi.formatFreqHz(cpu.currentFreqAvgHz())));
            lines.add(ChatUi.row("Cache", cpu.cacheSummary()));
            if (cpu.loadPercent() >= 0) {
                lines.add(ChatUi.row("Beban Saat Ini", ChatUi.progressBar(cpu.loadPercent() / 100.0, cfg.barLength())));
            }
            if (cpu.loadAverage()[0] >= 0) {
                lines.add(ChatUi.row("Load Average (1/5/15m)",
                        ChatUi.formatDecimal(cpu.loadAverage()[0]) + " / "
                                + ChatUi.formatDecimal(cpu.loadAverage()[1]) + " / "
                                + ChatUi.formatDecimal(cpu.loadAverage()[2])));
            }
            if (cpu.temperatureCelsius() > 0) {
                lines.add(ChatUi.row("Suhu CPU", ChatUi.formatOneDecimal(cpu.temperatureCelsius()) + " °C"));
            }
            lines.add(ChatUi.divider());
            Component footer = ChatUi.navFooter(sender, label, "cpu", cfg.clickableFooter());
            if (!footer.equals(Component.empty())) lines.add(footer);
            sendLines(sender, lines);
        });
    }

    private void handleRam(CommandSender sender, String label) {
        ChatUi.sendInfo(sender, "Membaca detail mesin RAM & JVM...");
        PluginConfig cfg = plugin.pluginConfig();
        plugin.asyncRunner().runAsync(() -> {
            RamSnapshot ram = hardware.collectRam();
            List<Component> lines = new ArrayList<>();
            lines.add(Component.empty());
            lines.add(ChatUi.header("ServerSpecs", "Detail RAM & JVM"));
            lines.add(ChatUi.divider());

            lines.add(ChatUi.section("Memori Fisik (Host)"));
            lines.add(ChatUi.row("Jenis / Tipe RAM", ram.primaryMemoryType()));
            lines.add(ChatUi.row("Dukungan ECC", ram.eccDetected() ? "Terdeteksi (ECC)" : "Tidak terdeteksi / Non-ECC"));
            if (ram.totalBytes() > 0) {
                lines.add(ChatUi.row("Total RAM", ChatUi.formatBytes(ram.totalBytes())));
                lines.add(ChatUi.row("Terpakai / Tersedia",
                        ChatUi.formatBytes(ram.usedBytes()) + " / " + ChatUi.formatBytes(ram.availableBytes())));
                lines.add(ChatUi.row("Penggunaan", ChatUi.progressBar((double) ram.usedBytes() / ram.totalBytes(), cfg.barLength())));
            }
            if (ram.swapTotalBytes() > 0) {
                lines.add(ChatUi.row("Swap", Component.text(
                        ChatUi.formatBytes(ram.swapUsedBytes()) + " / " + ChatUi.formatBytes(ram.swapTotalBytes()) + " ",
                        ChatUi.VALUE)
                        .append(ChatUi.progressBar((double) ram.swapUsedBytes() / ram.swapTotalBytes(), cfg.barLength()))));
            } else {
                lines.add(ChatUi.row("Swap", "Tidak aktif / 0 B"));
            }

            if (!ram.sticks().isEmpty()) {
                lines.add(ChatUi.section("Detail Modul / Slot RAM (" + ram.sticks().size() + " terdeteksi)"));
                int shown = 0;
                for (RamStick stick : ram.sticks()) {
                    if (shown >= 8) {
                        lines.add(ChatUi.note("...dan " + (ram.sticks().size() - shown) + " modul lainnya."));
                        break;
                    }
                    String speedStr = stick.clockSpeedHz() > 0
                            ? (stick.clockSpeedHz() / 1_000_000L) + " MT/s"
                            : "-";
                    String desc = ChatUi.formatBytes(stick.capacityBytes()) + " · " + stick.memoryType()
                            + " · " + speedStr + " · " + stick.manufacturer();
                    if (!stick.partNumber().equals("-")) {
                        desc += " (" + stick.partNumber() + ")";
                    }
                    lines.add(ChatUi.row(stick.bankLabel(), desc));
                    shown++;
                }
            } else {
                lines.add(ChatUi.note("Info slot SMBIOS (DDR/MHz/merek) disembunyikan oleh hypervisor/container."));
            }

            lines.add(ChatUi.section("Memori JVM (Server Minecraft)"));
            lines.add(ChatUi.row("Java / Vendor", ram.jvmVersion() + " (" + ram.jvmVendor() + ")"));
            lines.add(ChatUi.row("Heap Terpakai", Component.text(
                    ChatUi.formatBytes(ram.jvmHeapUsed()) + " / " + ChatUi.formatBytes(ram.jvmHeapMax()) + " ",
                    ChatUi.VALUE)
                    .append(ChatUi.progressBar((double) ram.jvmHeapUsed() / Math.max(1L, ram.jvmHeapMax()), cfg.barLength()))));
            lines.add(ChatUi.row("Heap Allocated", ChatUi.formatBytes(ram.jvmHeapCommitted())));
            lines.add(ChatUi.row("Non-Heap Used", ChatUi.formatBytes(ram.jvmNonHeapUsed())));
            lines.add(ChatUi.row("Garbage Collector", ram.gcNames()));
            lines.add(ChatUi.row("Profil GC", ram.gcHint()));
            lines.add(ChatUi.row("Uptime JVM", ChatUi.formatDuration(ram.jvmUptimeSeconds())));

            lines.add(ChatUi.divider());
            Component footer = ChatUi.navFooter(sender, label, "ram", cfg.clickableFooter());
            if (!footer.equals(Component.empty())) lines.add(footer);
            sendLines(sender, lines);
        });
    }

    private void handleDisk(CommandSender sender, String label) {
        ChatUi.sendInfo(sender, "Membaca informasi storage & partisi...");
        PluginConfig cfg = plugin.pluginConfig();
        plugin.asyncRunner().runAsync(() -> {
            StorageSnapshot storage = hardware.collectStorage();
            List<Component> lines = new ArrayList<>();
            lines.add(Component.empty());
            lines.add(ChatUi.header("ServerSpecs", "Detail Storage"));
            lines.add(ChatUi.divider());

            if (!storage.devices().isEmpty()) {
                lines.add(ChatUi.section("Perangkat Disk Fisik / Virtual"));
                for (DiskDevice d : storage.devices()) {
                    String io = (d.readBytes() > 0 || d.writeBytes() > 0)
                            ? " · R: " + ChatUi.formatBytes(d.readBytes()) + " / W: " + ChatUi.formatBytes(d.writeBytes())
                            : "";
                    lines.add(ChatUi.row(d.typeGuess(), d.model() + " (" + ChatUi.formatBytes(d.sizeBytes()) + ")" + io));
                }
            }

            lines.add(ChatUi.section("Partisi & Penggunaan"));
            for (FileStoreInfo fs : storage.mounts()) {
                double ratio = (double) fs.usedBytes() / Math.max(1L, fs.totalBytes());
                lines.add(ChatUi.row(fs.mount() + " [" + fs.fsType() + "]", Component.text(
                        ChatUi.formatBytes(fs.usedBytes()) + " / " + ChatUi.formatBytes(fs.totalBytes()) + " ",
                        ChatUi.VALUE)
                        .append(ChatUi.progressBar(ratio, cfg.barLength()))));
            }
            if (storage.totalCapacityBytes() > 0) {
                lines.add(ChatUi.row("Total Ruang Bebas", ChatUi.formatBytes(storage.freeCapacityBytes())));
            }

            lines.add(ChatUi.divider());
            Component footer = ChatUi.navFooter(sender, label, "disk", cfg.clickableFooter());
            if (!footer.equals(Component.empty())) lines.add(footer);
            sendLines(sender, lines);
        });
    }

    private void handleNetwork(CommandSender sender, String label) {
        ChatUi.sendInfo(sender, "Memeriksa koneksi, IPv4/IPv6 publik & antarmuka...");
        PluginConfig cfg = plugin.pluginConfig();
        boolean maskIp = shouldMaskIp(sender, cfg);

        plugin.asyncRunner().runAsync(() -> {
            NetworkSnapshot net = network.collectFullNetwork();
            PublicIpMeta m = net.publicMeta();

            List<Component> lines = new ArrayList<>();
            lines.add(Component.empty());
            lines.add(ChatUi.header("ServerSpecs", "Detail Koneksi & IP"));
            lines.add(ChatUi.divider());

            lines.add(ChatUi.section("Identitas IP Publik & Asal VPS"));
            lines.add(ChatUi.row("IPv4 Publik", ChatUi.maskIp(m.ipv4(), maskIp)));
            lines.add(ChatUi.row("IPv6 Publik", ChatUi.maskIp(m.ipv6(), maskIp)));
            lines.add(ChatUi.row("Provider / VPS", m.provider()));
            lines.add(ChatUi.row("ISP", m.isp()));
            lines.add(ChatUi.row("Organisasi", m.org()));
            lines.add(ChatUi.row("ASN", m.asn()));
            lines.add(ChatUi.row("Lokasi", m.location()));
            lines.add(ChatUi.row("Timezone", m.timezone()));
            lines.add(ChatUi.row("Tipe Jaringan", m.hostingFlag()));
            lines.add(ChatUi.row("IPv4 Lokal", net.localIpv4()));
            if (!net.dnsServers().isEmpty()) {
                lines.add(ChatUi.row("DNS Resolver", String.join(", ", net.dnsServers())));
            }

            lines.add(ChatUi.section("Uji Jangkauan Koneksi (TCP)"));
            for (ConnectivityProbe p : net.probes()) {
                if (p.reachable()) {
                    lines.add(ChatUi.row(p.label(), Component.text("Terhubung ", ChatUi.OK)
                            .append(Component.text("(" + p.latencyMs() + " ms)", ChatUi.colorForPing(p.latencyMs())))));
                } else {
                    lines.add(ChatUi.row(p.label(), Component.text("Gagal / Timeout", ChatUi.BAD)));
                }
            }

            if (!net.interfaces().isEmpty()) {
                lines.add(ChatUi.section("Antarmuka Jaringan Aktif"));
                int shown = 0;
                for (InterfaceInfo iface : net.interfaces()) {
                    if (shown >= 5) {
                        lines.add(ChatUi.note("...dan " + (net.interfaces().size() - shown) + " interface lainnya."));
                        break;
                    }
                    StringBuilder info = new StringBuilder();
                    info.append(iface.status()).append(" · MTU ").append(iface.mtu());
                    if (iface.linkSpeedBps() > 0) {
                        info.append(" · Link ").append(ChatUi.formatBitsPerSec(iface.linkSpeedBps()));
                    }
                    if (cfg.showMacAddress() && iface.mac() != null && !iface.mac().isBlank() && !iface.mac().equals("-")) {
                        info.append(" · MAC ").append(iface.mac());
                    }
                    lines.add(ChatUi.row(iface.name(), info.toString()));

                    if (!iface.ipv4List().isEmpty()) {
                        lines.add(ChatUi.note("IPv4: " + String.join(", ", iface.ipv4List())));
                    }
                    if (!iface.ipv6List().isEmpty()) {
                        lines.add(ChatUi.note("IPv6: " + String.join(", ", iface.ipv6List())));
                    }
                    if (iface.bytesRecv() >= 0 || iface.bytesSent() >= 0) {
                        lines.add(ChatUi.note("Traffic Rx: " + ChatUi.formatBytes(iface.bytesRecv())
                                + " (" + iface.packetsRecv() + " pkt) · Tx: " + ChatUi.formatBytes(iface.bytesSent())
                                + " (" + iface.packetsSent() + " pkt)"));
                    }
                    shown++;
                }
            }

            lines.add(ChatUi.note("Sumber metadata IP: " + m.sourceApi()));
            lines.add(ChatUi.divider());
            Component footer = ChatUi.navFooter(sender, label, "net", cfg.clickableFooter());
            if (!footer.equals(Component.empty())) lines.add(footer);
            sendLines(sender, lines);
        });
    }

    private void handleMinecraft(CommandSender sender, String label) {
        PluginConfig cfg = plugin.pluginConfig();
        plugin.asyncRunner().runGlobalSync(() -> {
            MinecraftSnapshot mc = minecraft.collect();
            RamSnapshot ram = hardware.collectRam();
            List<Component> lines = new ArrayList<>();
            lines.add(Component.empty());
            lines.add(ChatUi.header("ServerSpecs", "Minecraft & Paper Runtime"));
            lines.add(ChatUi.divider());

            lines.add(ChatUi.section("Software & Versi"));
            lines.add(ChatUi.row("Platform", mc.softwareName() + " " + mc.mcVersion()));
            lines.add(ChatUi.row("Bukkit API", mc.bukkitVersion()));
            lines.add(ChatUi.row("Java / JVM", ram.jvmVersion() + " (" + ram.jvmVendor() + ")"));
            lines.add(ChatUi.row("Bind Alamat", mc.bindIp() + ":" + mc.bindPort()));
            lines.add(ChatUi.row("Mode Online", mc.onlineMode() ? "Online (Mojang Auth)" : "Offline / Proxy"));
            lines.add(ChatUi.row("Folia Engine", plugin.asyncRunner().isFolia() ? "Aktif" : "Tidak (Paper Standar)"));

            lines.add(ChatUi.section("Performa Server"));
            lines.add(ChatUi.row("TPS / MSPT", formatTpsMspt(mc)));
            lines.add(ChatUi.row("Pemain Online", mc.onlinePlayers() + " / " + mc.maxPlayers()));
            lines.add(ChatUi.row("World / Chunk", mc.worldCount() + " world · " + mc.loadedChunks() + " chunk"));
            lines.add(ChatUi.row("Entity Aktif", String.valueOf(mc.loadedEntities())));
            lines.add(ChatUi.row("View / Sim Dist", mc.viewDistance() + " / "
                    + (mc.simulationDistance() > 0 ? mc.simulationDistance() : "-")));
            lines.add(ChatUi.row("Plugin Aktif", mc.enabledPlugins() + " / " + mc.totalPlugins()));

            lines.add(ChatUi.divider());
            Component footer = ChatUi.navFooter(sender, label, "mc", cfg.clickableFooter());
            if (!footer.equals(Component.empty())) lines.add(footer);
            sendLines(sender, lines);
        });
    }

    private void handleSpeedtest(CommandSender sender, String label) {
        PluginConfig cfg = plugin.pluginConfig();
        if (speedtest.isRunning()) {
            ChatUi.sendWarn(sender, "Speedtest sedang berjalan. Harap tunggu hingga selesai.");
            return;
        }
        long cd = speedtest.remainingCooldownSeconds(cfg);
        if (cd > 0) {
            ChatUi.sendWarn(sender, "Speedtest sedang cooldown. Coba lagi dalam " + cd + " detik.");
            return;
        }
        if (!speedtest.tryAcquire()) {
            ChatUi.sendWarn(sender, "Speedtest sedang berjalan. Harap tunggu.");
            return;
        }

        boolean maskIp = shouldMaskIp(sender, cfg);
        ChatUi.sendInfo(sender, "Memulai speedtest multi-endpoint (mohon tunggu ±10-20 detik)...");

        plugin.asyncRunner().runAsync(() -> {
            try {
                PublicIpMeta meta = network.fetchPublicIpMeta();
                SpeedtestResult res = speedtest.execute(cfg, msg -> ChatUi.sendInfo(sender, msg));

                List<Component> lines = new ArrayList<>();
                lines.add(Component.empty());
                lines.add(ChatUi.header("ServerSpecs", "Hasil Speedtest Server"));
                lines.add(ChatUi.divider());

                lines.add(ChatUi.row("IPv4 Publik", ChatUi.maskIp(meta.ipv4(), maskIp)));
                lines.add(ChatUi.row("Provider / ISP", meta.provider()));
                lines.add(ChatUi.row("Lokasi Server", meta.location()));
                lines.add(ChatUi.row("Koneksi Paralel", res.streamsUsed() + " stream"));

                lines.add(ChatUi.section("Hasil Pengukuran"));
                if (res.ping().success()) {
                    lines.add(ChatUi.row("Ping (Avg)", Component.text(
                            ChatUi.formatDecimal(res.ping().avgMs()) + " ms", ChatUi.colorForPing(res.ping().avgMs()))
                            .append(Component.text(" (min " + ChatUi.formatDecimal(res.ping().minMs())
                                    + " / max " + ChatUi.formatDecimal(res.ping().maxMs())
                                    + " / jitter " + ChatUi.formatDecimal(res.ping().jitterMs()) + " ms)", ChatUi.MUTED))));
                    lines.add(ChatUi.row("Target Ping", res.ping().endpoint()));
                } else {
                    lines.add(ChatUi.row("Ping", Component.text("Gagal: " + res.ping().error(), ChatUi.BAD)));
                }

                if (res.download().success()) {
                    double dl = res.download().mbps();
                    lines.add(ChatUi.row("Download", Component.text(ChatUi.formatMbps(dl), ChatUi.colorForSpeed(dl))
                            .append(Component.text(" · " + ChatUi.speedRating(dl), ChatUi.MUTED))));
                    lines.add(ChatUi.row("Detail DL", ChatUi.formatBytes(res.download().totalBytes())
                            + " dalam " + ChatUi.formatDecimal(res.download().elapsedSeconds()) + "d via " + res.download().endpoint()));
                } else {
                    lines.add(ChatUi.row("Download", Component.text("Gagal: " + res.download().error(), ChatUi.BAD)));
                }

                if (res.upload().success()) {
                    double ul = res.upload().mbps();
                    lines.add(ChatUi.row("Upload", Component.text(ChatUi.formatMbps(ul), ChatUi.colorForSpeed(ul))));
                    lines.add(ChatUi.row("Detail UL", ChatUi.formatBytes(res.upload().totalBytes())
                            + " dalam " + ChatUi.formatDecimal(res.upload().elapsedSeconds()) + "d via " + res.upload().endpoint()));
                } else {
                    lines.add(ChatUi.row("Upload", Component.text("Gagal: " + res.upload().error(), ChatUi.BAD)));
                }

                lines.add(ChatUi.divider());
                Component footer = ChatUi.navFooter(sender, label, "speedtest", cfg.clickableFooter());
                if (!footer.equals(Component.empty())) lines.add(footer);
                sendLines(sender, lines);
            } catch (Throwable t) {
                ChatUi.sendError(sender, "Speedtest gagal: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
            } finally {
                speedtest.release();
            }
        });
    }

    private void handleAll(CommandSender sender, String label) {
        handleOverview(sender, label);
        handleCpu(sender, label);
        handleRam(sender, label);
        handleDisk(sender, label);
        if (sender.hasPermission("serverspecs.network")) {
            handleNetwork(sender, label);
        }
        handleMinecraft(sender, label);
    }

    private void handleReload(CommandSender sender) {
        if (!sender.hasPermission("serverspecs.admin")) {
            ChatUi.sendError(sender, "Kamu tidak memiliki izin (serverspecs.admin).");
            return;
        }
        plugin.reloadPluginConfig();
        ChatUi.sendSuccess(sender, "Konfigurasi config.yml berhasil dimuat ulang.");
    }

    private void handleHelp(CommandSender sender, String label) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.empty());
        lines.add(ChatUi.header("ServerSpecs", "Daftar Perintah"));
        lines.add(ChatUi.divider());
        lines.add(helpItem("/" + label, "Ringkasan lengkap spesifikasi, jaringan & IPv4 publik"));
        lines.add(helpItem("/" + label + " cpu", "Detail prosesor, core, frekuensi, cache & beban"));
        lines.add(helpItem("/" + label + " ram", "Jenis RAM (DDR/ECC), slot fisik, swap, JVM Heap & GC"));
        lines.add(helpItem("/" + label + " disk", "Jenis storage (NVMe/SSD/HDD) & penggunaan partisi"));
        lines.add(helpItem("/" + label + " net", "Koneksi, antarmuka, DNS, IPv4/IPv6 publik & ISP/VPS"));
        lines.add(helpItem("/" + label + " mc", "Paper, TPS, MSPT, world, chunk, entity & plugin"));
        lines.add(helpItem("/" + label + " speedtest", "Uji kecepatan internet akurat (multi-endpoint)"));
        lines.add(helpItem("/" + label + " all", "Tampilkan seluruh kategori sekaligus"));
        lines.add(helpItem("/" + label + " reload", "Muat ulang config.yml"));
        lines.add(ChatUi.divider());
        sendLines(sender, lines);
    }

    private Component helpItem(String cmd, String desc) {
        return Component.text()
                .append(Component.text("  " + cmd, ChatUi.ACCENT)
                        .clickEvent(ClickEvent.suggestCommand(cmd))
                        .hoverEvent(HoverEvent.showText(Component.text("Klik untuk menyalin " + cmd, ChatUi.VALUE))))
                .append(Component.text(" — ", ChatUi.MUTED))
                .append(Component.text(desc, ChatUi.VALUE))
                .build();
    }

    private Component formatTpsMspt(MinecraftSnapshot mc) {
        if (mc.tps1m() < 0) return Component.text("Tidak tersedia", ChatUi.MUTED);
        Component comp = Component.text(
                ChatUi.formatDecimal(mc.tps1m()) + " / "
                        + ChatUi.formatDecimal(mc.tps5m()) + " / "
                        + ChatUi.formatDecimal(mc.tps15m()),
                ChatUi.colorForTps(mc.tps1m()));
        if (mc.msptAvg() >= 0) {
            comp = comp.append(Component.text(" · MSPT ", ChatUi.MUTED))
                    .append(Component.text(ChatUi.formatDecimal(mc.msptAvg()) + " ms",
                            mc.msptAvg() <= 35.0 ? ChatUi.OK : (mc.msptAvg() <= 48.0 ? ChatUi.WARN : ChatUi.BAD)));
        }
        return comp;
    }

    private boolean shouldMaskIp(CommandSender sender, PluginConfig cfg) {
        return cfg.maskPublicIp() && !sender.hasPermission("serverspecs.admin");
    }

    private static String combineNonEmpty(String a, String b) {
        boolean ha = a != null && !a.isBlank() && !a.equals("Tidak diketahui");
        boolean hb = b != null && !b.isBlank() && !b.equals("Tidak diketahui");
        if (ha && hb) return a + " " + b;
        if (ha) return a;
        if (hb) return b;
        return "Tidak diketahui";
    }

    private static void sendLines(CommandSender sender, List<Component> lines) {
        for (Component line : lines) {
            ChatUi.send(sender, line);
        }
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender,
                                                @NotNull Command command,
                                                @NotNull String label,
                                                @NotNull String[] args) {
        if (!sender.hasPermission("serverspecs.use")) return List.of();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String s : SUBCOMMANDS) {
                if (s.equals("reload") && !sender.hasPermission("serverspecs.admin")) continue;
                if (s.equals("net") && !sender.hasPermission("serverspecs.network")) continue;
                if (s.equals("speedtest") && !sender.hasPermission("serverspecs.speedtest")) continue;
                if (s.startsWith(prefix)) out.add(s);
            }
            return out;
        }
        return Arrays.asList();
    }
}
