package id.serverspecs.collector;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;

/**
 * Mengumpulkan metrik runtime Minecraft & Paper (TPS, MSPT, world, chunk, entity, plugin).
 * Kompatibel di Paper 1.20.1 - 26.4.x tanpa NMS/CraftBukkit internals.
 */
public final class MinecraftCollector {

    public record MinecraftSnapshot(
            String softwareName,
            String mcVersion,
            String bukkitVersion,
            double tps1m,
            double tps5m,
            double tps15m,
            double msptAvg,
            int onlinePlayers,
            int maxPlayers,
            int worldCount,
            int loadedChunks,
            int loadedEntities,
            int enabledPlugins,
            int totalPlugins,
            int viewDistance,
            int simulationDistance,
            boolean onlineMode,
            String bindIp,
            int bindPort
    ) {}

    public MinecraftSnapshot collect() {
        Server server = Bukkit.getServer();
        String software = safeSoftwareName(server);
        String mcVersion = safeMcVersion(server);
        String bukkitVersion = server.getBukkitVersion();

        double[] tps = readTps(server);
        double mspt = readMspt(server);

        int online = server.getOnlinePlayers().size();
        int maxPlayers = server.getMaxPlayers();

        int worldCount = server.getWorlds().size();
        int chunks = 0;
        int entities = 0;
        for (World w : server.getWorlds()) {
            try {
                chunks += w.getLoadedChunks().length;
            } catch (Throwable ignored) {}
            try {
                entities += w.getEntityCount();
            } catch (Throwable ignored) {
                try {
                    entities += w.getEntities().size();
                } catch (Throwable ignored2) {}
            }
        }

        Plugin[] plugins = server.getPluginManager().getPlugins();
        int enabled = 0;
        for (Plugin p : plugins) {
            if (p.isEnabled()) enabled++;
        }

        int viewDist = server.getViewDistance();
        int simDist = readSimulationDistance(server);
        boolean onlineMode = server.getOnlineMode();
        String bindIp = server.getIp() == null || server.getIp().isBlank() ? "0.0.0.0 (Semua interface)" : server.getIp();
        int port = server.getPort();

        return new MinecraftSnapshot(
                software, mcVersion, bukkitVersion,
                tps[0], tps[1], tps[2], mspt,
                online, maxPlayers,
                worldCount, chunks, entities,
                enabled, plugins.length,
                viewDist, simDist,
                onlineMode, bindIp, port
        );
    }

    private String safeSoftwareName(Server server) {
        try {
            return server.getName();
        } catch (Throwable ignored) {
            return "Paper";
        }
    }

    private String safeMcVersion(Server server) {
        try {
            return server.getMinecraftVersion();
        } catch (Throwable ignored) {
            return server.getVersion();
        }
    }

    private double[] readTps(Server server) {
        try {
            Method m = server.getClass().getMethod("getTPS");
            Object res = m.invoke(server);
            if (res instanceof double[] arr && arr.length >= 3) {
                return new double[]{
                        Math.min(20.0, arr[0]),
                        Math.min(20.0, arr[1]),
                        Math.min(20.0, arr[2])
                };
            }
        } catch (Throwable ignored) {}
        return new double[]{-1.0, -1.0, -1.0};
    }

    private double readMspt(Server server) {
        try {
            Method m = server.getClass().getMethod("getAverageTickTime");
            Object res = m.invoke(server);
            if (res instanceof Double d) {
                return d;
            }
        } catch (Throwable ignored) {}
        return -1.0;
    }

    private int readSimulationDistance(Server server) {
        try {
            Method m = server.getClass().getMethod("getSimulationDistance");
            Object res = m.invoke(server);
            if (res instanceof Integer i) return i;
        } catch (Throwable ignored) {}
        return -1;
    }
}
