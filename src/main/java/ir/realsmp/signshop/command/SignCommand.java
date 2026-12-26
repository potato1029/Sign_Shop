package ir.realsmp.signshop.command;

import ir.realsmp.signshop.service.ShopService;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class SignCommand implements CommandExecutor {
    private final JavaPlugin plugin;
    private final ShopService shops;
    public SignCommand(JavaPlugin plugin, ShopService shops) { this.plugin = plugin; this.shops = shops; }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage("This command is player-only."); return true; }
        if (args.length == 0 || !args[0].equalsIgnoreCase("shop")) {
            player.sendMessage(ChatColor.LIGHT_PURPLE + "SignShop commands: /sign shop");
            return true;
        }
        if (args.length == 1) {
            player.sendMessage(ChatColor.LIGHT_PURPLE + "Shop commands: create, price, item, amount, addmember, removemember, addcoowner, removecoowner, info, delete, transfer");
            player.sendMessage(ChatColor.GRAY + "Admin: /sign shop admin cooldown <seconds> (0 = off)");
            return true;
        }
        if (args.length == 4 && args[1].equalsIgnoreCase("admin") && args[2].equalsIgnoreCase("cooldown")) {
            if (!player.hasPermission("signshop.admin")) {
                player.sendMessage(ChatColor.RED + "You do not have permission.");
                return true;
            }
            try {
                int seconds = Integer.parseInt(args[3]);
                if (seconds < 0 || seconds > 86400) {
                    player.sendMessage(ChatColor.RED + "Cooldown must be between 0 and 86400 seconds.");
                    return true;
                }
                plugin.getConfig().set("shops.cooldown.seconds", seconds);
                plugin.getConfig().set("shops.cooldown.enabled", seconds > 0);
                plugin.saveConfig();
                player.sendMessage(ChatColor.GREEN + (seconds == 0
                        ? "Shop purchase cooldown disabled."
                        : "Shop purchase cooldown set to " + seconds + " seconds."));
            } catch (NumberFormatException exception) {
                player.sendMessage(ChatColor.RED + "Usage: /sign shop admin cooldown <seconds>");
            }
            return true;
        }
        player.sendMessage(ChatColor.YELLOW + "This command is being implemented; shop registration, purchases and role checks are still pending.");
        return true;
    }
}
