package id.serverspecs.config;

import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;

/**
 * Konfigurasi typed dari config.yml agar mudah diakses di seluruh modul.
 */
public final class PluginConfig {

    private final int barLength;
    private final boolean clickableFooter;
    private final boolean maskPublicIp;
    private final boolean showHostname;
    private final boolean showMacAddress;

    private final int connectTimeoutSeconds;
    private final int requestTimeoutSeconds;
    private final int pingSamples;
    private final int downloadDurationSeconds;
    private final int uploadDurationSeconds;
    private final int parallelStreams;
    private final int cooldownSeconds;
    private final long downloadBytesPerRequest;
    private final long uploadBytesPerRequest;
    private final List<String> downloadEndpoints;
    private final List<String> uploadEndpoints;

    public PluginConfig(FileConfiguration cfg) {
        this.barLength = clamp(cfg.getInt("ui.bar-length", 12), 6, 24);
        this.clickableFooter = cfg.getBoolean("ui.clickable-footer", true);
        this.maskPublicIp = cfg.getBoolean("privacy.mask-public-ip", false);
        this.showHostname = cfg.getBoolean("privacy.show-hostname", true);
        this.showMacAddress = cfg.getBoolean("privacy.show-mac-address", true);

        this.connectTimeoutSeconds = clamp(cfg.getInt("speedtest.connect-timeout-seconds", 8), 3, 30);
        this.requestTimeoutSeconds = clamp(cfg.getInt("speedtest.request-timeout-seconds", 20), 5, 60);
        this.pingSamples = clamp(cfg.getInt("speedtest.ping-samples", 5), 2, 10);
        this.downloadDurationSeconds = clamp(cfg.getInt("speedtest.download-duration-seconds", 8), 3, 25);
        this.uploadDurationSeconds = clamp(cfg.getInt("speedtest.upload-duration-seconds", 8), 3, 25);
        this.parallelStreams = clamp(cfg.getInt("speedtest.parallel-streams", 2), 1, 6);
        this.cooldownSeconds = clamp(cfg.getInt("speedtest.cooldown-seconds", 15), 0, 300);
        this.downloadBytesPerRequest = Math.max(1_000_000L, cfg.getLong("speedtest.download-bytes-per-request", 25_000_000L));
        this.uploadBytesPerRequest = Math.max(500_000L, cfg.getLong("speedtest.upload-bytes-per-request", 10_000_000L));

        List<String> dl = cfg.getStringList("speedtest.download-endpoints");
        this.downloadEndpoints = dl.isEmpty() ? List.of(
                "https://speed.cloudflare.com/__down?bytes=%d",
                "https://nbg1-speed.hetzner.com/100MB.bin",
                "https://proof.ovh.net/files/10Mb.dat",
                "https://cachefly.cachefly.net/10mb.test"
        ) : List.copyOf(dl);

        List<String> ul = cfg.getStringList("speedtest.upload-endpoints");
        this.uploadEndpoints = ul.isEmpty() ? List.of(
                "https://speed.cloudflare.com/__up",
                "https://httpbin.org/post"
        ) : List.copyOf(ul);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public int barLength() { return barLength; }
    public boolean clickableFooter() { return clickableFooter; }
    public boolean maskPublicIp() { return maskPublicIp; }
    public boolean showHostname() { return showHostname; }
    public boolean showMacAddress() { return showMacAddress; }

    public int connectTimeoutSeconds() { return connectTimeoutSeconds; }
    public int requestTimeoutSeconds() { return requestTimeoutSeconds; }
    public int pingSamples() { return pingSamples; }
    public int downloadDurationSeconds() { return downloadDurationSeconds; }
    public int uploadDurationSeconds() { return uploadDurationSeconds; }
    public int parallelStreams() { return parallelStreams; }
    public int cooldownSeconds() { return cooldownSeconds; }
    public long downloadBytesPerRequest() { return downloadBytesPerRequest; }
    public long uploadBytesPerRequest() { return uploadBytesPerRequest; }
    public List<String> downloadEndpoints() { return downloadEndpoints; }
    public List<String> uploadEndpoints() { return uploadEndpoints; }
}
