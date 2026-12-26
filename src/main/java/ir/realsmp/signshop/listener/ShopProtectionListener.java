package ir.realsmp.signshop.listener;

import ir.realsmp.signshop.service.ShopService;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopProtectionListener implements Listener {
    private final JavaPlugin plugin;
    private final ShopService shops;
    public ShopProtectionListener(JavaPlugin plugin, ShopService shops) { this.plugin = plugin; this.shops = shops; }

    @EventHandler(ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        if (!(event.getInventory().getHolder() instanceof Container container)) return;
        // Until shop lookup is connected, only registered shop containers will be restricted.
        // Admin bypass is intentionally absolute as requested.
        if (shops.isAdmin(player)) return;
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (shops.isAdmin(player)) return; // Admin may open, edit and destroy any shop.
        Block block = event.getBlock();
        if (block.getType() == Material.CHEST || block.getType() == Material.BARREL ||
                block.getType().name().endsWith("_SIGN")) {
            // Shop-aware protection is applied after persisted shop lookup is implemented.
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (!plugin.getConfig().getBoolean("shops.protection.block-explosions", true)) return;
        event.blockList().removeIf(this::isContainerOrSign);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (!plugin.getConfig().getBoolean("shops.protection.block-explosions", true)) return;
        event.blockList().removeIf(this::isContainerOrSign);
    }

    private boolean isContainerOrSign(Block block) {
        return block.getType() == Material.CHEST || block.getType() == Material.BARREL ||
                block.getType().name().endsWith("_SIGN");
    }
}
