package id.serverspecs.collector;

import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.ComputerSystem;
import oshi.hardware.GlobalMemory;
import oshi.hardware.HWDiskStore;
import oshi.hardware.HardwareAbstractionLayer;
import oshi.hardware.PhysicalMemory;
import oshi.hardware.Sensors;
import oshi.hardware.VirtualMemory;
import oshi.software.os.FileSystem;
import oshi.software.os.OSFileStore;
import oshi.software.os.OperatingSystem;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.RuntimeMXBean;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Mengumpulkan informasi hardware lengkap menggunakan OSHI 6.6.5 + fallback Linux/JVM yang aman.
 * Semua pemanggilan native dibungkus try-catch agar tidak crash di container / Pterodactyl / VPS terbatas.
 */
public final class HardwareCollector {

    public record SystemSnapshot(
            String osName,
            String kernel,
            String arch,
            int bitness,
            long osUptimeSeconds,
            String hostname,
            String hostManufacturer,
            String hostModel,
            String firmwareInfo,
            String environmentType,
            int processCount,
            int threadCount
    ) {}

    public record CpuSnapshot(
            String name,
            String vendor,
            String microArch,
            int packages,
            int physicalCores,
            int logicalThreads,
            long baseFreqHz,
            long maxFreqHz,
            long currentFreqAvgHz,
            double loadPercent,
            double[] loadAverage,
            double temperatureCelsius,
            String cacheSummary
    ) {}

    public record RamStick(
            String bankLabel,
            long capacityBytes,
            long clockSpeedHz,
            String memoryType,
            String manufacturer,
            String partNumber
    ) {}

    public record RamSnapshot(
            long totalBytes,
            long usedBytes,
            long availableBytes,
            long swapTotalBytes,
            long swapUsedBytes,
            long virtualTotalBytes,
            long virtualUsedBytes,
            String primaryMemoryType,
            boolean eccDetected,
            List<RamStick> sticks,
            String jvmVersion,
            String jvmVendor,
            long jvmUptimeSeconds,
            long jvmHeapUsed,
            long jvmHeapCommitted,
            long jvmHeapMax,
            long jvmNonHeapUsed,
            String gcNames,
            String gcHint
    ) {}

    public record DiskDevice(
            String name,
            String model,
            String typeGuess,
            long sizeBytes,
            long readBytes,
            long writeBytes
    ) {}

    public record FileStoreInfo(
            String name,
            String mount,
            String fsType,
            long totalBytes,
            long usedBytes,
            long usableBytes
    ) {}

    public record StorageSnapshot(
            List<DiskDevice> devices,
            List<FileStoreInfo> mounts,
            long totalCapacityBytes,
            long usedCapacityBytes,
            long freeCapacityBytes
    ) {}

    private final SystemInfo systemInfo;

    public HardwareCollector() {
        SystemInfo si;
        try {
            si = new SystemInfo();
        } catch (Throwable ignored) {
            si = null;
        }
        this.systemInfo = si;
    }

    public SystemSnapshot collectSystem() {
        String osName = System.getProperty("os.name", "Unknown") + " " + System.getProperty("os.version", "");
        String kernel = System.getProperty("os.version", "Tidak diketahui");
        String arch = System.getProperty("os.arch", "Unknown");
        int bitness = arch.contains("64") ? 64 : 32;
        long uptime = -1L;
        String hostname = resolveHostname();
        String manufacturer = "Tidak diketahui";
        String model = "Tidak diketahui";
        String firmware = "Tidak diketahui";
        int processes = -1;
        int threads = -1;

        if (systemInfo != null) {
            try {
                OperatingSystem os = systemInfo.getOperatingSystem();
                osName = (os.getFamily() + " " + os.getVersionInfo().getVersion()).trim();
                String codeName = os.getVersionInfo().getCodeName();
                if (codeName != null && !codeName.isBlank()) {
                    osName += " (" + codeName + ")";
                }
                String build = os.getVersionInfo().getBuildNumber();
                if (build != null && !build.isBlank()) {
                    kernel = build;
                }
                bitness = os.getBitness();
                uptime = os.getSystemUptime();
                processes = os.getProcessCount();
                threads = os.getThreadCount();
            } catch (Throwable ignored) {}

            try {
                ComputerSystem cs = systemInfo.getHardware().getComputerSystem();
                if (isUseful(cs.getManufacturer())) manufacturer = cs.getManufacturer().trim();
                if (isUseful(cs.getModel())) model = cs.getModel().trim();
                String fwVendor = cs.getFirmware().getManufacturer();
                String fwVer = cs.getFirmware().getVersion();
                if (isUseful(fwVendor) || isUseful(fwVer)) {
                    firmware = ((isUseful(fwVendor) ? fwVendor.trim() : "") + " "
                            + (isUseful(fwVer) ? fwVer.trim() : "")).trim();
                }
            } catch (Throwable ignored) {}
        }

        String envType = detectEnvironment(manufacturer, model);
        return new SystemSnapshot(osName, kernel, arch, bitness, uptime, hostname,
                manufacturer, model, firmware, envType, processes, threads);
    }

    public CpuSnapshot collectCpu() {
        String name = "Tidak diketahui";
        String vendor = "Tidak diketahui";
        String microArch = "Tidak diketahui";
        int packages = 1;
        int physical = Runtime.getRuntime().availableProcessors();
        int logical = Runtime.getRuntime().availableProcessors();
        long baseFreq = -1L;
        long maxFreq = -1L;
        long avgCurFreq = -1L;
        double loadPct = -1.0;
        double[] loadAvg = new double[]{-1.0, -1.0, -1.0};
        double tempC = -1.0;
        String cacheSummary = "Tidak tersedia";

        if (systemInfo != null) {
            try {
                HardwareAbstractionLayer hal = systemInfo.getHardware();
                CentralProcessor cpu = hal.getProcessor();
                CentralProcessor.ProcessorIdentifier id = cpu.getProcessorIdentifier();
                if (isUseful(id.getName())) name = id.getName().trim().replaceAll("\\s+", " ");
                if (isUseful(id.getVendor())) vendor = id.getVendor().trim();
                if (isUseful(id.getMicroarchitecture())) microArch = id.getMicroarchitecture().trim();

                packages = Math.max(1, cpu.getPhysicalPackageCount());
                physical = Math.max(1, cpu.getPhysicalProcessorCount());
                logical = Math.max(1, cpu.getLogicalProcessorCount());
                baseFreq = id.getVendorFreq();
                maxFreq = cpu.getMaxFreq();

                try {
                    long[] freqs = cpu.getCurrentFreq();
                    if (freqs != null && freqs.length > 0) {
                        long sum = 0L;
                        int count = 0;
                        for (long f : freqs) {
                            if (f > 0) {
                                sum += f;
                                count++;
                            }
                        }
                        if (count > 0) avgCurFreq = sum / count;
                    }
                } catch (Throwable ignored) {}

                try {
                    long[] prevTicks = cpu.getSystemCpuLoadTicks();
                    Thread.sleep(1000L);
                    double load = cpu.getSystemCpuLoadBetweenTicks(prevTicks);
                    if (load >= 0.0) loadPct = Math.min(100.0, load * 100.0);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (Throwable ignored) {}

                // Fallback ke CPU proses JVM jika hasil host OSHI masih 0% / tidak terbaca di container
                if (loadPct <= 0.0) {
                    try {
                        java.lang.management.OperatingSystemMXBean osBean =
                                ManagementFactory.getOperatingSystemMXBean();
                        if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
                            double procLoad = sunOs.getProcessCpuLoad();
                            if (procLoad >= 0.0) {
                                loadPct = Math.min(100.0, procLoad * 100.0);
                            } else {
                                double sysLoad = sunOs.getCpuLoad();
                                if (sysLoad >= 0.0) loadPct = Math.min(100.0, sysLoad * 100.0);
                            }
                        }
                    } catch (Throwable ignored) {}
                }

                try {
                    double[] la = cpu.getSystemLoadAverage(3);
                    if (la != null && la.length == 3) loadAvg = la;
                } catch (Throwable ignored) {}

                try {
                    List<CentralProcessor.ProcessorCache> caches = cpu.getProcessorCaches();
                    if (caches != null && !caches.isEmpty()) {
                        long l2 = 0L, l3 = 0L;
                        for (CentralProcessor.ProcessorCache c : caches) {
                            if (c.getLevel() == 2) l2 = Math.max(l2, c.getCacheSize());
                            else if (c.getLevel() == 3) l3 = Math.max(l3, c.getCacheSize());
                        }
                        List<String> parts = new ArrayList<>();
                        if (l2 > 0) parts.add("L2: " + formatCache(l2));
                        if (l3 > 0) parts.add("L3: " + formatCache(l3));
                        if (!parts.isEmpty()) cacheSummary = String.join(" | ", parts);
                    }
                } catch (Throwable ignored) {}

                try {
                    Sensors sensors = hal.getSensors();
                    double t = sensors.getCpuTemperature();
                    if (t > 0.0 && t < 150.0) tempC = t;
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
        }

        return new CpuSnapshot(name, vendor, microArch, packages, physical, logical,
                baseFreq, maxFreq, avgCurFreq, loadPct, loadAvg, tempC, cacheSummary);
    }

    public RamSnapshot collectRam() {
        long total = -1L, available = -1L, used = -1L;
        long swapTotal = -1L, swapUsed = -1L;
        long virtTotal = -1L, virtUsed = -1L;
        List<RamStick> sticks = new ArrayList<>();
        boolean eccDetected = detectLinuxEcc();
        String primaryType = "Tidak terdeteksi (SMBIOS disembunyikan)";

        if (systemInfo != null) {
            try {
                GlobalMemory mem = systemInfo.getHardware().getMemory();
                total = mem.getTotal();
                available = mem.getAvailable();
                used = Math.max(0L, total - available);

                try {
                    VirtualMemory vm = mem.getVirtualMemory();
                    swapTotal = vm.getSwapTotal();
                    swapUsed = vm.getSwapUsed();
                    virtTotal = vm.getVirtualMax();
                    virtUsed = vm.getVirtualInUse();
                } catch (Throwable ignored) {}

                try {
                    List<PhysicalMemory> physicalMemories = mem.getPhysicalMemory();
                    Set<String> types = new LinkedHashSet<>();
                    if (physicalMemories != null) {
                        for (PhysicalMemory pm : physicalMemories) {
                            String type = isUseful(pm.getMemoryType()) ? pm.getMemoryType().trim() : "Unknown";
                            String mfg = isUseful(pm.getManufacturer()) ? pm.getManufacturer().trim() : "-";
                            String bank = isUseful(pm.getBankLabel()) ? pm.getBankLabel().trim() : "Slot";
                            String part = isUseful(pm.getPartNumber()) ? pm.getPartNumber().trim() : "-";
                            sticks.add(new RamStick(bank, pm.getCapacity(), pm.getClockSpeed(), type, mfg, part));
                            if (!type.equalsIgnoreCase("Unknown")) {
                                types.add(type);
                            }
                            if (type.toUpperCase(Locale.ROOT).contains("ECC")
                                    || part.toUpperCase(Locale.ROOT).contains("ECC")) {
                                eccDetected = true;
                            }
                        }
                    }
                    if (!types.isEmpty()) {
                        primaryType = String.join(" / ", types);
                    }
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
        }

        // Fallback tipe RAM jika running di VPS/Docker dimana SMBIOS tidak dapat dibaca
        if (primaryType.startsWith("Tidak terdeteksi")) {
            String fallbackType = readDmidecodeTypeHint();
            if (fallbackType != null) {
                primaryType = fallbackType;
            }
        }
        if (eccDetected && !primaryType.toUpperCase(Locale.ROOT).contains("ECC")) {
            primaryType = primaryType + " (ECC)";
        }

        // Metrik JVM
        Runtime rt = Runtime.getRuntime();
        MemoryMXBean memBean = ManagementFactory.getMemoryMXBean();
        RuntimeMXBean rtBean = ManagementFactory.getRuntimeMXBean();

        MemoryUsage heap = memBean.getHeapMemoryUsage();
        MemoryUsage nonHeap = memBean.getNonHeapMemoryUsage();

        long jvmHeapUsed = heap.getUsed();
        long jvmHeapCommitted = heap.getCommitted();
        long jvmHeapMax = heap.getMax() > 0 ? heap.getMax() : rt.maxMemory();
        long jvmNonHeapUsed = Math.max(0L, nonHeap.getUsed());

        List<String> gcList = new ArrayList<>();
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcList.add(gc.getName());
        }
        String gcNames = gcList.isEmpty() ? "Default JVM GC" : String.join(", ", gcList);

        String gcHint = detectGcHint(rtBean.getInputArguments(), gcNames);
        String jvmVersion = System.getProperty("java.version", "Unknown");
        String jvmVendor = System.getProperty("java.vendor", "Unknown");
        long jvmUptimeSec = rtBean.getUptime() / 1000L;

        return new RamSnapshot(total, used, available, swapTotal, swapUsed, virtTotal, virtUsed,
                primaryType, eccDetected, sticks, jvmVersion, jvmVendor, jvmUptimeSec,
                jvmHeapUsed, jvmHeapCommitted, jvmHeapMax, jvmNonHeapUsed, gcNames, gcHint);
    }

    public StorageSnapshot collectStorage() {
        List<DiskDevice> devices = new ArrayList<>();
        List<FileStoreInfo> mounts = new ArrayList<>();
        long total = 0L;
        long free = 0L;

        if (systemInfo != null) {
            try {
                List<HWDiskStore> diskStores = systemInfo.getHardware().getDiskStores();
                for (HWDiskStore ds : diskStores) {
                    if (ds.getSize() <= 0) continue;
                    String model = isUseful(ds.getModel()) ? ds.getModel().trim() : ds.getName();
                    String type = detectDiskType(ds.getName(), model);
                    devices.add(new DiskDevice(ds.getName(), model, type,
                            ds.getSize(), ds.getReadBytes(), ds.getWriteBytes()));
                }
            } catch (Throwable ignored) {}

            try {
                FileSystem fs = systemInfo.getOperatingSystem().getFileSystem();
                Set<String> seenMounts = new LinkedHashSet<>();
                for (OSFileStore store : fs.getFileStores()) {
                    long storeTotal = store.getTotalSpace();
                    if (storeTotal <= 0) continue;
                    String fsType = store.getType() == null ? "" : store.getType().toLowerCase(Locale.ROOT);
                    // Lewati pseudo filesystem virtual di Linux
                    if (fsType.equals("tmpfs") || fsType.equals("devtmpfs") || fsType.equals("overlay")
                            || fsType.equals("squashfs") || fsType.equals("proc") || fsType.equals("sysfs")) {
                        continue;
                    }
                    String mountKey = store.getMount() + "|" + storeTotal;
                    if (!seenMounts.add(mountKey)) continue;

                    long storeUsable = Math.max(0L, store.getUsableSpace());
                    long storeUsed = Math.max(0L, storeTotal - storeUsable);
                    mounts.add(new FileStoreInfo(store.getName(), store.getMount(),
                            store.getType(), storeTotal, storeUsed, storeUsable));
                    total += storeTotal;
                    free += storeUsable;
                }
            } catch (Throwable ignored) {}
        }

        // Fallback jika container membatasi OSFileStore
        if (mounts.isEmpty()) {
            try {
                java.io.File cwd = new java.io.File(".").getCanonicalFile();
                long t = cwd.getTotalSpace();
                long u = cwd.getUsableSpace();
                if (t > 0) {
                    mounts.add(new FileStoreInfo("Server Storage", cwd.getPath(), "Default", t, Math.max(0L, t - u), u));
                    total = t;
                    free = u;
                }
            } catch (Throwable ignored) {}
        }

        return new StorageSnapshot(devices, mounts, total, Math.max(0L, total - free), free);
    }

    private String detectEnvironment(String manufacturer, String model) {
        String combined = (manufacturer + " " + model).toLowerCase(Locale.ROOT);
        boolean dockerEnv = Files.exists(Path.of("/.dockerenv"));
        String cgroup = readSmallFile(Path.of("/proc/1/cgroup")).toLowerCase(Locale.ROOT);

        if (dockerEnv || cgroup.contains("docker") || cgroup.contains("containerd") || cgroup.contains("kubepods")) {
            return "Container (Docker / Pterodactyl / Kubernetes)";
        }
        if (cgroup.contains("lxc") || combined.contains("lxc")) {
            return "Container (LXC)";
        }
        if (combined.contains("kvm") || combined.contains("qemu")) return "VPS / VM (KVM / QEMU)";
        if (combined.contains("vmware")) return "VPS / VM (VMware)";
        if (combined.contains("microsoft") || combined.contains("hyper-v")) return "VPS / VM (Hyper-V)";
        if (combined.contains("xen")) return "VPS / VM (Xen)";
        if (combined.contains("virtualbox")) return "VM (VirtualBox)";
        if (combined.contains("amazon") || combined.contains("ec2")) return "Cloud VPS (AWS EC2)";
        if (combined.contains("google")) return "Cloud VPS (Google Cloud)";
        if (combined.contains("digitalocean")) return "Cloud VPS (DigitalOcean)";
        if (combined.contains("hetzner")) return "Dedicated / Cloud (Hetzner)";
        if (combined.contains("ovh")) return "Dedicated / Cloud (OVH)";
        if (combined.contains("vultr")) return "Cloud VPS (Vultr)";
        if (combined.contains("linode")) return "Cloud VPS (Linode / Akamai)";
        return "Bare-Metal / VPS (Tidak terdeteksi hypervisor khusus)";
    }

    private String detectDiskType(String name, String model) {
        String s = (name + " " + model).toLowerCase(Locale.ROOT);
        if (s.contains("nvme")) return "NVMe SSD";
        if (s.contains("virtio") || s.contains("vda") || s.contains("vdb")) return "VirtIO (Virtual Disk)";
        if (s.contains("ssd") || s.contains("solid") || s.contains("flash")) return "SATA/SAS SSD";
        if (s.contains("hdd") || s.contains("barracuda") || s.contains("ironwolf") || s.contains("wd ")) return "HDD";
        // Cek rotational flag di Linux /sys/block/<dev>/queue/rotational
        String dev = name == null ? "" : name.replace("/dev/", "").replaceAll("\\d+$", "");
        if (!dev.isBlank()) {
            String rot = readSmallFile(Path.of("/sys/block/" + dev + "/queue/rotational")).trim();
            if (rot.equals("0")) return "SSD / Non-Rotational";
            if (rot.equals("1")) return "HDD / Rotational";
        }
        return "Storage";
    }

    private boolean detectLinuxEcc() {
        try {
            Path edac = Path.of("/sys/devices/system/edac/mc");
            if (Files.isDirectory(edac)) {
                try (var stream = Files.list(edac)) {
                    return stream.anyMatch(p -> p.getFileName().toString().startsWith("mc"));
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private String readDmidecodeTypeHint() {
        String memInfo = readSmallFile(Path.of("/proc/meminfo"));
        if (!memInfo.isBlank()) {
            // Tidak menyediakan DDR generation secara langsung, tapi mengkonfirmasi sistem Linux aktif
            return "Virtual / Terbatas (Host menyembunyikan SMBIOS DDR)";
        }
        return null;
    }

    private String detectGcHint(List<String> vmArgs, String gcNames) {
        String joined = String.join(" ", vmArgs) + " " + gcNames;
        if (joined.contains("UseZGC") || joined.contains("ZGC")) {
            return joined.contains("ZGenerational") ? "Generational ZGC (Latensi sangat rendah)" : "ZGC";
        }
        if (joined.contains("UseShenandoahGC") || joined.contains("Shenandoah")) {
            return "Shenandoah GC (Low-pause)";
        }
        if (joined.contains("UseG1GC") || joined.contains("G1 ")) {
            boolean aikar = joined.contains("G1NewSizePercent") && joined.contains("G1ReservePercent");
            return aikar ? "G1GC (Optimasi Aikar's Flags terdeteksi)" : "G1GC (Standar rekomendasi Paper)";
        }
        return "Default JVM";
    }

    private static String resolveHostname() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            if (host != null && !host.isBlank()) return host;
        } catch (Throwable ignored) {}
        String envHost = System.getenv("HOSTNAME");
        return envHost != null && !envHost.isBlank() ? envHost : "Tidak diketahui";
    }

    private static String formatCache(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return (bytes / 1024L) + " KB";
        }
        return bytes + " B";
    }

    private static String readSmallFile(Path path) {
        try {
            if (Files.isReadable(path)) {
                return Files.readString(path);
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static boolean isUseful(String s) {
        if (s == null) return false;
        String t = s.trim();
        return !t.isEmpty() && !t.equalsIgnoreCase("unknown") && !t.equalsIgnoreCase("none")
                && !t.equalsIgnoreCase("default string") && !t.equalsIgnoreCase("to be filled by o.e.m.");
    }
}