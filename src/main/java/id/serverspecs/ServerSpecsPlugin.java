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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class ServerSpecsPlugin extends JavaPlugin implements CommandExecutor {

    @Override
    public void onEnable() {
        var cmd = getCommand("serverspecs");
        if (cmd != null) {
            cmd.setExecutor(this);
        }
        getLogger().info("ServerSpecs 1.0 aktif! Gunakan /serverspecs (atau /specs).");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        sender.sendMessage(ChatColor.YELLOW + "Mengambil data spesifikasi mesin & jaringan (~1 detik)...");

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            List<String> lines = collectSpecs();
            Bukkit.getScheduler().runTask(this, () -> {
                for (String line : lines) {
                    sender.sendMessage(line);
                }
            });
        });
        return true;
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

        // Sistem & Server
        out.add(section("Sistem & Server"));
        out.add(kv("OS", os + " (" + System.getProperty("os.arch") + ")"));
        out.add(kv("Host/Board", safe(cs.getManufacturer()) + " " + safe(cs.getModel())));
        out.add(kv("Uptime Host", formatDuration(os.getSystemUptime())));
        out.add(kv("Server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion() + " | Java " + System.getProperty("java.version")));
        double[] tps = Bukkit.getTPS();
        out.add(kv("TPS (1m/5m/15m)", String.format(Locale.US, "%.2f / %.2f / %.2f", tps[0], tps[1], tps[2])));

        // CPU
        out.add(section("Prosesor (CPU)"));
        out.add(kv("Model", safe(cpuId.getName())));
        out.add(kv("Vendor / Arch", safe(cpuId.getVendor()) + " | " + (cpuId.isCpu64bit() ? "64-bit" : "32-bit")));
        out.add(kv("Core / Thread", cpu.getPhysicalProcessorCount() + " core fisik / " + cpu.getLogicalProcessorCount() + " thread logis"));
        out.add(kv("Clock Base / Max", formatHz(cpuId.getVendorFreq()) + " / " + formatHz(cpu.getMaxFreq())));
        out.add(kv("Beban CPU Host", String.format(Locale.US, "%.1f%%", cpuLoadPct)));

        // RAM & JVM
        long totalRam = mem.getTotal();
        long availRam = mem.getAvailable();
        long usedRam = totalRam - availRam;
        out.add(section("Memori (RAM & JVM)"));
        out.add(kv("RAM Mesin", formatBytes(usedRam) + " / " + formatBytes(totalRam)
                + String.format(Locale.US, " (%.1f%%)", totalRam > 0 ? (usedRam * 100.0 / totalRam) : 0.0)));
        out.add(kv("Swap Mesin", formatBytes(mem.getVirtualMemory().getSwapUsed()) + " / " + formatBytes(mem.getVirtualMemory().getSwapTotal())));

        List<PhysicalMemory> sticks = mem.getPhysicalMemory();
        if (sticks.isEmpty()) {
            out.add(kv("Detail Modul RAM", "Tidak diekspos oleh hypervisor/container"));
        } else {
            for (int i = 0; i < sticks.size(); i++) {
                PhysicalMemory pm = sticks.get(i);
                String speed = pm.getClockSpeed() > 0 ? (pm.getClockSpeed() / 1_000_000L) + " MHz" : "N/A";
                out.add(kv("DIMM #" + (i + 1), formatBytes(pm.getCapacity()) + " " + safe(pm.getMemoryType()) + " @ " + speed));
            }
        }

        Runtime rt = Runtime.getRuntime();
        long jvmUsed = rt.totalMemory() - rt.freeMemory();
        out.add(kv("JVM Heap", formatBytes(jvmUsed) + " terpakai / " + formatBytes(rt.totalMemory()) + " alokasi / " + formatBytes(rt.maxMemory()) + " maks"));

        // Storage
        out.add(section("Penyimpanan (Storage)"));
        FileSystem fs = os.getFileSystem();
        for (OSFileStore store : fs.getFileStores()) {
            long total = store.getTotalSpace();
            if (total <= 0) {
                continue;
            }
            long usable = store.getUsableSpace();
            long used = total - usable;
            out.add(kv(store.getMount() + " (" + store.getType() + ")",
                    formatBytes(used) + " / " + formatBytes(total) + " (sisa " + formatBytes(usable) + ")"));
        }

        // Jaringan
        out.add(section("Jaringan (Network)"));
        boolean foundNic = false;
        for (int i = 0; i < nics.size(); i++) {
            NetworkIF nic = nics.get(i);
            nic.updateAttributes();
            String[] ipv4 = nic.getIPv4addr();
            String[] ipv6 = nic.getIPv6addr();
            if (ipv4.length == 0 && ipv6.length == 0) {
                continue;
            }
            foundNic = true;
            long speedBps = nic.getSpeed();
            String linkSpeed = speedBps > 0 ? String.format(Locale.US, "%.0f Mbps", speedBps / 1_000_000.0) : "Tidak diketahui (virtual/container)";
            long rxDelta = Math.max(0L, nic.getBytesRecv() - rxBefore[i]);
            long txDelta = Math.max(0L, nic.getBytesSent() - txBefore[i]);

            out.add(kv("Interface", nic.getName() + " (" + safe(nic.getDisplayName()) + ")"));
            out.add(kv("  IP", "v4=" + (ipv4.length > 0 ? Arrays.toString(ipv4) : "-")
                    + " | v6=" + (ipv6.length > 0 ? Arrays.toString(ipv6) : "-")));
            out.add(kv("  Link Speed", linkSpeed));
            out.add(kv("  Traffic 1s", "RX " + formatBytes(rxDelta) + "/s | TX " + formatBytes(txDelta) + "/s"));
            out.add(kv("  Total RX/TX", formatBytes(nic.getBytesRecv()) + " / " + formatBytes(nic.getBytesSent())));
        }
        if (!foundNic) {
            out.add(kv("Interface", "Tidak ada interface IP aktif yang terdeteksi"));
        }

        out.add(ChatColor.DARK_GRAY + "========================================");
        return out;
    }

    private String section(String title) {
        return ChatColor.AQUA + "" + ChatColor.BOLD + "\n[" + title + "]";
    }

    private String kv(String key, String value) {
        return ChatColor.GRAY + " • " + ChatColor.WHITE + key + ": " + ChatColor.GREEN + value;
    }

    private String safe(String s) {
        return (s == null || s.isBlank()) ? "Tidak diketahui" : s.trim();
    }

    private String formatHz(long hz) {
        if (hz <= 0) {
            return "N/A";
        }
        return String.format(Locale.US, "%.2f GHz", hz / 1_000_000_000.0);
    }

    private String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        String[] units = {"KB", "MB", "GB", "TB"};
        double val = bytes;
        int idx = -1;
        while (val >= 1024.0 && idx < units.length - 1) {
            val /= 1024.0;
            idx++;
        }
        return String.format(Locale.US, "%.2f %s", val, units[idx]);
    }

    private String formatDuration(long seconds) {
        Duration d = Duration.ofSeconds(Math.max(0L, seconds));
        long days = d.toDays();
        long hours = d.toHoursPart();
        long minutes = d.toMinutesPart();
        return days + "h " + hours + "j " + minutes + "m";
    }
}
