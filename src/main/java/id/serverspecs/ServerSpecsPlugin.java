package id.serverspecs;

import id.serverspecs.collector.HardwareCollector;
import id.serverspecs.collector.MinecraftCollector;
import id.serverspecs.collector.NetworkCollector;
import id.serverspecs.command.ServerSpecsCommand;
import id.serverspecs.config.PluginConfig;
import id.serverspecs.speedtest.SpeedtestService;
import id.serverspecs.util.AsyncRunner;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * ServerSpecs v2.0.0 - Plugin diagnostik server Paper 1.20.1 - 26.4.x (dan Purpur / Folia).
 */
public final class ServerSpecsPlugin extends JavaPlugin {

    private PluginConfig pluginConfig;
    private AsyncRunner asyncRunner;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.pluginConfig = new PluginConfig(getConfig());
        this.asyncRunner = new AsyncRunner(this);

        HardwareCollector hardware = new HardwareCollector();
        NetworkCollector network = new NetworkCollector();
        MinecraftCollector minecraft = new MinecraftCollector();
        SpeedtestService speedtest = new SpeedtestService();

        PluginCommand cmd = getCommand("serverspecs");
        if (cmd != null) {
            ServerSpecsCommand executor = new ServerSpecsCommand(this, hardware, network, minecraft, speedtest);
            cmd.setExecutor(executor);
            cmd.setTabCompleter(executor);
        } else {
            getLogger().severe("Command 'serverspecs' tidak ditemukan di plugin.yml!");
        }

        getLogger().info("ServerSpecs v" + getDescription().getVersion() + " aktif"
                + (asyncRunner.isFolia() ? " (mode Folia)" : " (mode Paper/Bukkit)") + ".");
    }

    @Override
    public void onDisable() {
        if (asyncRunner != null) {
            asyncRunner.shutdown();
        }
        getLogger().info("ServerSpecs dimatikan.");
    }

    public void reloadPluginConfig() {
        reloadConfig();
        this.pluginConfig = new PluginConfig(getConfig());
    }

    public PluginConfig pluginConfig() {
        return pluginConfig;
    }

    public AsyncRunner asyncRunner() {
        return asyncRunner;
    }
}
