package id.serverspecs.speedtest;

import id.serverspecs.config.PluginConfig;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Mesin speedtest akurat & tangguh untuk VPS/Dedicated server:
 * - Memakai Java HttpClient (HTTP/1.1 + HTTP/2, redirect otomatis, timeout terkendali)
 * - Fallback multi-endpoint (Cloudflare, Hetzner, OVH, CacheFly, httpbin)
 * - Warmup TLS/DNS sebelum pengukuran ping -> Min / Avg / Max + Jitter
 * - Download & Upload multi-stream dengan batas durasi agar akurat di link lambat hingga 10 Gbps
 * - Upload menggunakan Content-Length tetap agar tidak ditolak 411/400 oleh CDN/proxy
 */
public final class SpeedtestService {

    public record PingResult(
            boolean success,
            String endpoint,
            double minMs,
            double avgMs,
            double maxMs,
            double jitterMs,
            String error
    ) {}

    public record TransferResult(
            boolean success,
            String endpoint,
            double mbps,
            long totalBytes,
            double elapsedSeconds,
            String error
    ) {}

    public record SpeedtestResult(
            PingResult ping,
            TransferResult download,
            TransferResult upload,
            int streamsUsed
    ) {}

    private static final String USER_AGENT = "ServerSpecs/2.0 (Java HttpClient; Minecraft Paper Diagnostic)";

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong lastFinishMillis = new AtomicLong(0L);

    public boolean isRunning() {
        return running.get();
    }

    public long remainingCooldownSeconds(PluginConfig cfg) {
        long cooldownMs = cfg.cooldownSeconds() * 1000L;
        if (cooldownMs <= 0L) return 0L;
        long elapsed = System.currentTimeMillis() - lastFinishMillis.get();
        if (elapsed >= cooldownMs) return 0L;
        return (cooldownMs - elapsed + 999L) / 1000L;
    }

    public boolean tryAcquire() {
        return running.compareAndSet(false, true);
    }

    public void release() {
        lastFinishMillis.set(System.currentTimeMillis());
        running.set(false);
    }

    public SpeedtestResult execute(PluginConfig cfg, Consumer<String> progress) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(cfg.connectTimeoutSeconds()))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();

        progress.accept("Mengukur latensi & jitter...");
        PingResult ping = measurePing(client, cfg);

        progress.accept("Mengukur kecepatan Download (" + cfg.parallelStreams() + " stream)...");
        TransferResult download = measureDownload(client, cfg);

        progress.accept("Mengukur kecepatan Upload (" + cfg.parallelStreams() + " stream)...");
        TransferResult upload = measureUpload(client, cfg);

        return new SpeedtestResult(ping, download, upload, cfg.parallelStreams());
    }

    private PingResult measurePing(HttpClient client, PluginConfig cfg) {
        List<String> pingUrls = List.of(
                "https://speed.cloudflare.com/__down?bytes=0",
                "https://1.1.1.1/cdn-cgi/trace",
                "https://www.google.com/generate_204"
        );
        List<String> errors = new ArrayList<>();
        int samples = cfg.pingSamples();

        for (String url : pingUrls) {
            String hostLabel = safeHost(url);
            try {
                // Warmup DNS + TCP + TLS handshake agar sampel ping pertama tidak melambung
                HttpRequest warmupReq = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(cfg.connectTimeoutSeconds()))
                        .header("User-Agent", USER_AGENT)
                        .header("Cache-Control", "no-cache")
                        .GET()
                        .build();
                HttpResponse<Void> warmupResp = client.send(warmupReq, HttpResponse.BodyHandlers.discarding());
                if (warmupResp.statusCode() < 200 || warmupResp.statusCode() >= 400) {
                    errors.add(hostLabel + ": HTTP " + warmupResp.statusCode());
                    continue;
                }

                List<Double> rtts = new ArrayList<>(samples);
                for (int i = 0; i < samples; i++) {
                    HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(cfg.connectTimeoutSeconds()))
                            .header("User-Agent", USER_AGENT)
                            .header("Cache-Control", "no-cache")
                            .GET()
                            .build();
                    long t0 = System.nanoTime();
                    HttpResponse<Void> resp = client.send(req, HttpResponse.BodyHandlers.discarding());
                    long t1 = System.nanoTime();
                    if (resp.statusCode() >= 200 && resp.statusCode() < 400) {
                        rtts.add((t1 - t0) / 1_000_000.0);
                    }
                }

                if (rtts.isEmpty()) {
                    errors.add(hostLabel + ": tidak ada respons valid");
                    continue;
                }

                double min = Double.MAX_VALUE;
                double max = 0.0;
                double sum = 0.0;
                double jitterSum = 0.0;
                for (int i = 0; i < rtts.size(); i++) {
                    double v = rtts.get(i);
                    min = Math.min(min, v);
                    max = Math.max(max, v);
                    sum += v;
                    if (i > 0) jitterSum += Math.abs(v - rtts.get(i - 1));
                }
                double avg = sum / rtts.size();
                double jitter = rtts.size() > 1 ? jitterSum / (rtts.size() - 1) : 0.0;
                return new PingResult(true, hostLabel, min, avg, max, jitter, null);
            } catch (Throwable t) {
                errors.add(hostLabel + ": " + shortError(t));
            }
        }
        return new PingResult(false, "-", -1, -1, -1, -1, String.join("; ", errors));
    }

    private TransferResult measureDownload(HttpClient client, PluginConfig cfg) {
        List<String> errors = new ArrayList<>();
        long maxDurationNs = cfg.downloadDurationSeconds() * 1_000_000_000L;
        int streams = cfg.parallelStreams();

        for (String template : cfg.downloadEndpoints()) {
            String url = template.contains("%d")
                    ? String.format(template, cfg.downloadBytesPerRequest())
                    : template;
            String hostLabel = safeHost(url);

            // Uji cepat apakah endpoint bisa diakses (hindari 403/404/timeout panjang)
            if (!quickProbeReachable(client, url, cfg.connectTimeoutSeconds())) {
                errors.add(hostLabel + ": tidak dapat dijangkau / ditolak");
                continue;
            }

            AtomicLong totalBytes = new AtomicLong(0L);
            AtomicReference<String> lastErr = new AtomicReference<>(null);
            AtomicBoolean stop = new AtomicBoolean(false);
            long deadlineNs = System.nanoTime() + maxDurationNs;
            long startNs = System.nanoTime();

            ExecutorService pool = Executors.newFixedThreadPool(streams);
            CountDownLatch latch = new CountDownLatch(streams);

            for (int i = 0; i < streams; i++) {
                pool.submit(() -> {
                    byte[] buffer = new byte[64 * 1024];
                    try {
                        while (!stop.get() && System.nanoTime() < deadlineNs) {
                            String cacheBust = url + (url.contains("?") ? "&" : "?") + "t=" + System.nanoTime();
                            HttpRequest req = HttpRequest.newBuilder(URI.create(cacheBust))
                                    .timeout(Duration.ofSeconds(cfg.requestTimeoutSeconds()))
                                    .header("User-Agent", USER_AGENT)
                                    .header("Cache-Control", "no-cache")
                                    .GET()
                                    .build();
                            HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                                lastErr.set("HTTP " + resp.statusCode());
                                try (InputStream ignored = resp.body()) {
                                    // tutup stream agar koneksi tidak bocor
                                }
                                break;
                            }
                            try (InputStream is = resp.body()) {
                                int n;
                                while (!stop.get() && System.nanoTime() < deadlineNs && (n = is.read(buffer)) != -1) {
                                    totalBytes.addAndGet(n);
                                }
                            }
                        }
                    } catch (Throwable t) {
                        lastErr.compareAndSet(null, shortError(t));
                    } finally {
                        latch.countDown();
                    }
                });
            }

            try {
                latch.await(cfg.downloadDurationSeconds() + 6L, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                stop.set(true);
                pool.shutdownNow();
            }

            long bytes = totalBytes.get();
            double elapsedSec = Math.max(0.05, (System.nanoTime() - startNs) / 1_000_000_000.0);
            if (bytes > 0L) {
                double mbps = (bytes * 8.0) / elapsedSec / 1_000_000.0;
                return new TransferResult(true, hostLabel, mbps, bytes, elapsedSec, null);
            }
            errors.add(hostLabel + ": " + (lastErr.get() != null ? lastErr.get() : "0 byte diterima"));
        }

        return new TransferResult(false, "-", -1, 0, 0, String.join("; ", errors));
    }

    private TransferResult measureUpload(HttpClient client, PluginConfig cfg) {
        List<String> errors = new ArrayList<>();
        long maxDurationNs = cfg.uploadDurationSeconds() * 1_000_000_000L;
        int streams = cfg.parallelStreams();

        int primarySize = (int) Math.min(Integer.MAX_VALUE, Math.min(cfg.uploadBytesPerRequest(), 20_000_000L));
        Random rng = new Random();

        for (String url : cfg.uploadEndpoints()) {
            String hostLabel = safeHost(url);
            int payloadSize = url.contains("httpbin.org") ? Math.min(primarySize, 1_000_000) : primarySize;
            byte[] payload = new byte[payloadSize];
            rng.nextBytes(payload);

            // Uji 1x dulu untuk memastikan endpoint menerima POST dengan baik
            long probeStart = System.nanoTime();
            int probeStatus = sendSingleUpload(client, url, payload, cfg.requestTimeoutSeconds());
            if (probeStatus == 413 && payloadSize > 500_000) {
                // Retry otomatis dengan payload 500 KB jika server membatasi ukuran request
                payloadSize = 500_000;
                payload = new byte[payloadSize];
                rng.nextBytes(payload);
                probeStart = System.nanoTime();
                probeStatus = sendSingleUpload(client, url, payload, cfg.requestTimeoutSeconds());
            }

            if (probeStatus < 200 || probeStatus >= 300) {
                errors.add(hostLabel + ": " + (probeStatus > 0 ? "HTTP " + probeStatus : "koneksi gagal/timeout"));
                continue;
            }

            AtomicLong totalBytes = new AtomicLong(payloadSize);
            AtomicReference<String> lastErr = new AtomicReference<>(null);
            AtomicBoolean stop = new AtomicBoolean(false);
            long startNs = probeStart;
            long deadlineNs = startNs + maxDurationNs;
            final byte[] finalPayload = payload;
            final int finalPayloadSize = payloadSize;

            ExecutorService pool = Executors.newFixedThreadPool(streams);
            CountDownLatch latch = new CountDownLatch(streams);

            for (int i = 0; i < streams; i++) {
                pool.submit(() -> {
                    try {
                        while (!stop.get() && System.nanoTime() < deadlineNs) {
                            int status = sendSingleUpload(client, url, finalPayload, cfg.requestTimeoutSeconds());
                            if (status >= 200 && status < 300) {
                                totalBytes.addAndGet(finalPayloadSize);
                            } else {
                                lastErr.compareAndSet(null, status > 0 ? "HTTP " + status : "upload terputus");
                                break;
                            }
                        }
                    } catch (Throwable t) {
                        lastErr.compareAndSet(null, shortError(t));
                    } finally {
                        latch.countDown();
                    }
                });
            }

            try {
                latch.await(cfg.uploadDurationSeconds() + 6L, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                stop.set(true);
                pool.shutdownNow();
            }

            long bytes = totalBytes.get();
            double elapsedSec = Math.max(0.05, (System.nanoTime() - startNs) / 1_000_000_000.0);
            if (bytes > 0L) {
                double mbps = (bytes * 8.0) / elapsedSec / 1_000_000.0;
                return new TransferResult(true, hostLabel, mbps, bytes, elapsedSec, null);
            }
            errors.add(hostLabel + ": " + (lastErr.get() != null ? lastErr.get() : "0 byte terkirim"));
        }

        return new TransferResult(false, "-", -1, 0, 0, String.join("; ", errors));
    }

    private int sendSingleUpload(HttpClient client, String url, byte[] payload, int timeoutSec) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSec))
                    .header("User-Agent", USER_AGENT)
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                    .build();
            HttpResponse<Void> resp = client.send(req, HttpResponse.BodyHandlers.discarding());
            return resp.statusCode();
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private boolean quickProbeReachable(HttpClient client, String url, int timeoutSec) {
        try {
            String probeUrl = url.contains("__down?bytes=")
                    ? url.replaceAll("bytes=\\d+", "bytes=1024")
                    : url;
            HttpRequest req = HttpRequest.newBuilder(URI.create(probeUrl))
                    .timeout(Duration.ofSeconds(Math.min(5, timeoutSec)))
                    .header("User-Agent", USER_AGENT)
                    .header("Cache-Control", "no-cache")
                    .GET()
                    .build();
            HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream ignored = resp.body()) {
                return resp.statusCode() >= 200 && resp.statusCode() < 400;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String safeHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null ? host : url;
        } catch (Throwable ignored) {
            return url;
        }
    }

    private static String shortError(Throwable t) {
        String name = t.getClass().getSimpleName();
        String msg = t.getMessage();
        if (msg == null || msg.isBlank()) return name;
        if (msg.length() > 60) msg = msg.substring(0, 60) + "...";
        return msg;
    }
}