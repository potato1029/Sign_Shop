package ir.realsmp.signshop;

import ir.realsmp.signshop.command.SignCommand;
import ir.realsmp.signshop.config.Settings;
import ir.realsmp.signshop.database.Database;
import ir.realsmp.signshop.listener.ShopProtectionListener;
import ir.realsmp.signshop.service.ShopService;
import org.bukkit.plugin.java.JavaPlugin;

public final class SignShopPlugin extends JavaPlugin {
    private Database database;
    private ShopService shopService;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Settings settings = new Settings(this);
        database = new Database(this, settings);
        try {
            database.connect();
            database.createSchema();
        } catch (Exception exception) {
            getLogger().severe("Could not connect to MariaDB. SignShop will be disabled.");
            exception.printStackTrace();
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        shopService = new ShopService(this, database, settings);
        getServer().getPluginManager().registerEvents(new ShopProtectionListener(this, shopService), this);
        if (getCommand("sign") != null) {
            getCommand("sign").setExecutor(new SignCommand(this, shopService));
        }
        getLogger().info("SignShop enabled. Database schema is ready.");
    }

    @Override
    public void onDisable() {
        if (database != null) database.close();
    }

    public ShopService shops() { return shopService; }
    public Database database() { return database; }
}
