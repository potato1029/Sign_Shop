package ir.realsmp.signshop.service;

import ir.realsmp.signshop.config.Settings;
import ir.realsmp.signshop.database.Database;
import ir.realsmp.signshop.model.Shop;
import ir.realsmp.signshop.model.ShopRole;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ShopService {
    private final JavaPlugin plugin;
    private final Database database;
    private final Settings settings;
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();

    public ShopService(JavaPlugin plugin, Database database, Settings settings) {
        this.plugin = plugin; this.database = database; this.settings = settings;
    }

    public boolean isAdmin(Player player) { return player.hasPermission("signshop.admin"); }

    // Cooldown is disabled by default; a future admin-only setting controls it.
    public boolean isOnCooldown(Player player, long shopId) {
        if (!settings.cooldownEnabled() || settings.cooldownSeconds() <= 0) return false;
        String key = player.getUniqueId() + ":" + shopId;
        long now = System.currentTimeMillis();
        Long last = cooldowns.get(key);
        if (last == null || now - last >= settings.cooldownSeconds() * 1000L) {
            cooldowns.put(key, now);
            return false;
        }
        return true;
    }

    public ShopRole roleAt(Player player, Location container) {
        if (isAdmin(player)) return ShopRole.OWNER;
        // Database-backed role lookup is wired in the next implementation pass.
        return ShopRole.NONE;
    }

    public Database database() { return database; }
    public Settings settings() { return settings; }
}
