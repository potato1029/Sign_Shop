package ir.realsmp.signshop.config;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

public final class Settings {
    private final JavaPlugin plugin;
    public Settings(JavaPlugin plugin) { this.plugin = plugin; }
    private FileConfiguration c() { return plugin.getConfig(); }

    public String dbUrl() {
        return "jdbc:mariadb://" + c().getString("database.host", "127.0.0.1") + ":" +
                c().getInt("database.port", 3306) + "/" + c().getString("database.name", "realsmp") +
                "?useSsl=" + c().getBoolean("database.use-ssl", false);
    }
    public String dbUser() { return c().getString("database.username", "realsmp"); }
    public String dbPassword() { return c().getString("database.password", "CHANGE_ME"); }
    public int minPrice() { return c().getInt("shops.price.minimum", 1); }
    public int maxPrice() { return c().getInt("shops.price.maximum", 1_000_000); }
    public int cooldownSeconds() { return c().getInt("shops.cooldown.seconds", 0); }
    public boolean cooldownEnabled() { return c().getBoolean("shops.cooldown.enabled", false); }
    public boolean adminFullBypass() { return c().getBoolean("shops.protection.admin-full-bypass", true); }
}
