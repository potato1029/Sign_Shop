
package ir.realsmp.signshop.database;

import ir.realsmp.signshop.config.Settings;
import org.bukkit.plugin.java.JavaPlugin;
import org.mariadb.jdbc.Driver;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

public final class Database {
    private final JavaPlugin plugin;
    private final Settings settings;
    private Connection connection;

    public Database(JavaPlugin plugin, Settings settings) {
        this.plugin = plugin;
        this.settings = settings;
    }

    public synchronized void connect() throws SQLException {
        close();

        try {
            Driver driver = new Driver();

            Properties properties = new Properties();
            properties.setProperty("user", settings.dbUser());
            properties.setProperty("password", settings.dbPassword());

            connection = driver.connect(settings.dbUrl(), properties);

            if (connection == null) {
                throw new SQLException(
                    "MariaDB Driver rejected the database URL: "
                    + settings.dbUrl()
                );
            }

            plugin.getLogger().info(
                "Successfully connected to MariaDB."
            );

        } catch (SQLException e) {
            plugin.getLogger().severe(
                "MariaDB connection failed: " + e.getMessage()
            );
            throw e;
        }
    }

    public synchronized Connection connection() throws SQLException {
        if (connection == null || connection.isClosed()) {
            connect();
        }

        return connection;
    }

    public synchronized void createSchema() throws SQLException {
        try (Statement s = connection().createStatement()) {

            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS signshop_shops (
                  shop_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  world_name VARCHAR(64) NOT NULL,
                  sign_x INT NOT NULL,
                  sign_y INT NOT NULL,
                  sign_z INT NOT NULL,
                  container_x INT NOT NULL,
                  container_y INT NOT NULL,
                  container_z INT NOT NULL,
                  owner_uuid CHAR(36) NOT NULL,
                  owner_name VARCHAR(16) NOT NULL,
                  item_data LONGTEXT NOT NULL,
                  amount_per_purchase INT NOT NULL,
                  price BIGINT NOT NULL,
                  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  UNIQUE KEY uq_sign_location(
                    world_name, sign_x, sign_y, sign_z
                  ),
                  UNIQUE KEY uq_container_location(
                    world_name, container_x, container_y, container_z
                  )
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);

            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS signshop_roles (
                  shop_id BIGINT NOT NULL,
                  player_uuid CHAR(36) NOT NULL,
                  player_name VARCHAR(16) NOT NULL,
                  role ENUM('COOWNER','MEMBER') NOT NULL,
                  PRIMARY KEY(shop_id, player_uuid),
                  CONSTRAINT fk_signshop_roles_shop
                    FOREIGN KEY(shop_id)
                    REFERENCES signshop_shops(shop_id)
                    ON DELETE CASCADE
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);

            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS signshop_transactions (
                  transaction_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  shop_id BIGINT NOT NULL,
                  buyer_uuid CHAR(36) NOT NULL,
                  buyer_name VARCHAR(16) NOT NULL,
                  item_material VARCHAR(80) NOT NULL,
                  item_amount INT NOT NULL,
                  price BIGINT NOT NULL,
                  purchased_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  INDEX idx_shop_time(shop_id, purchased_at),
                  INDEX idx_buyer_time(buyer_uuid, purchased_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        }
    }

    public synchronized void close() {
        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
            }
        } catch (SQLException e) {
            plugin.getLogger().warning(
                "Error closing MariaDB connection: " + e.getMessage()
            );
        } finally {
            connection = null;
        }
    }
}
