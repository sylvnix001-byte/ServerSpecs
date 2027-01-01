package id.serverspecs.util;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Helper eksekusi async yang kompatibel di Paper 1.20.1 - 26.4.x sekaligus aman di Folia.
 */
public final class AsyncRunner {

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);
    private final Plugin plugin;
    private final ExecutorService executor;
    private final boolean folia;

    public AsyncRunner(Plugin plugin) {
        this.plugin = plugin;
        this.folia = detectFolia();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "ServerSpecs-Worker-" + THREAD_COUNTER.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        this.executor = Executors.newFixedThreadPool(4, factory);
    }

    private static boolean detectFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    public boolean isFolia() {
        return folia;
    }

    public void runAsync(Runnable task) {
        if (!plugin.isEnabled()) {
            return;
        }
        executor.submit(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                plugin.getLogger().warning("Async task error: " + t.getMessage());
            }
        });
    }

    /**
     * Menjalankan task ringan di main thread (atau GlobalRegionScheduler pada Folia)
     * untuk membaca metrik Bukkit seperti world/chunks/entities secara aman.
     */
    public void runGlobalSync(Runnable task) {
        if (!plugin.isEnabled()) {
            return;
        }
        if (folia) {
            try {
                Method getGlobalScheduler = Bukkit.class.getMethod("getGlobalRegionScheduler");
                Object scheduler = getGlobalScheduler.invoke(null);
                Method runMethod = scheduler.getClass().getMethod("run", Plugin.class, Consumer.class);
                Consumer<Object> consumer = scheduledTask -> task.run();
                runMethod.invoke(scheduler, plugin, consumer);
                return;
            } catch (Throwable ignored) {
                // fallback below
            }
        }
        Bukkit.getScheduler().runTask(plugin, task);
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
