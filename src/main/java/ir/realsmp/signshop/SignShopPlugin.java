package ir.realsmp.signshop;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.Sign;
import org.bukkit.block.Chest;
import org.bukkit.block.BlockFace;
import org.bukkit.block.sign.Side;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Display;
import org.bukkit.util.Vector;
import org.bukkit.util.Transformation;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.FluidCollisionMode;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;

import java.lang.reflect.Method;
import java.sql.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SignShopPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private Connection db;
    private final Map<String, Shop> shops = new ConcurrentHashMap<>();
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
    private Object vaultEconomy;
    private long cooldownSeconds;

    @Override public void onEnable() {
        saveDefaultConfig();
        getConfig().options().copyDefaults(true);
        saveConfig();
        try {
            Class.forName("org.mariadb.jdbc.Driver");
            String url = "jdbc:mariadb://" + getConfig().getString("database.host","127.0.0.1") + ":" +
                    getConfig().getInt("database.port",3306) + "/" + getConfig().getString("database.name","realsmp") + "?useSsl=" + getConfig().getBoolean("database.use-ssl",false);
            Properties p = new Properties();
            p.setProperty("user", getConfig().getString("database.username","realsmp"));
            p.setProperty("password", getConfig().getString("database.password","CHANGE_ME"));
            db = new org.mariadb.jdbc.Driver().connect(url,p);
            if (db == null) throw new SQLException("MariaDB driver returned null connection");
            try (Statement s = db.createStatement()) {
                s.executeUpdate("CREATE TABLE IF NOT EXISTS signshop_shops_v2 (id BIGINT PRIMARY KEY AUTO_INCREMENT, shop_key VARCHAR(190) NOT NULL UNIQUE, sign_key VARCHAR(190) NOT NULL UNIQUE, world_name VARCHAR(100) NOT NULL, sx INT NOT NULL, sy INT NOT NULL, sz INT NOT NULL, cx INT NOT NULL, cy INT NOT NULL, cz INT NOT NULL, owner_uuid VARCHAR(36) NOT NULL, owner_name VARCHAR(16) NOT NULL, item_data MEDIUMTEXT NOT NULL, item_type VARCHAR(80) NOT NULL, amount INT NOT NULL DEFAULT 1, price BIGINT NOT NULL DEFAULT 1)");
                s.executeUpdate("CREATE TABLE IF NOT EXISTS signshop_roles_v2 (shop_id BIGINT NOT NULL, player_uuid VARCHAR(36) NOT NULL, player_name VARCHAR(16) NOT NULL, role_name VARCHAR(16) NOT NULL, PRIMARY KEY(shop_id,player_uuid))");
                s.executeUpdate("CREATE TABLE IF NOT EXISTS signshop_transactions_v2 (id BIGINT PRIMARY KEY AUTO_INCREMENT, shop_id BIGINT NOT NULL, buyer_uuid VARCHAR(36) NOT NULL, buyer_name VARCHAR(16) NOT NULL, owner_uuid VARCHAR(36) NOT NULL, owner_name VARCHAR(16) NOT NULL, item_type VARCHAR(80) NOT NULL, quantity INT NOT NULL, price BIGINT NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX(owner_uuid), INDEX(buyer_uuid))");
                s.executeUpdate("CREATE TABLE IF NOT EXISTS signshop_holograms_v1 (shop_id BIGINT PRIMARY KEY, enabled TINYINT(1) NOT NULL DEFAULT 1)");
                try { s.executeUpdate("ALTER TABLE signshop_transactions_v2 ADD COLUMN item_data MEDIUMTEXT NULL"); } catch (SQLException ignored) { }
            }
            loadShops();
        } catch (Exception e) {
            getLogger().severe("Database startup failed: " + e.getMessage());
            e.printStackTrace();
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        cooldownSeconds = getConfig().getLong("shops.cooldown.seconds",0);
        getServer().getPluginManager().registerEvents(this,this);
        PluginCommand cmd = getCommand("sign_shop");
        if (cmd != null) { cmd.setExecutor(this); cmd.setTabCompleter((sender,c,alias,args)-> completions(args)); }
        hookVault();
        Bukkit.getScheduler().runTaskTimer(this,()->{for(Shop shop:shops.values()){refreshVisuals(shop);updateHologramVisibility(shop);}},20L,10L);
        getLogger().info("SignShop loaded " + shops.size() + " shops. Vault economy " + (vaultEconomy == null ? "not found (purchases disabled)" : "hooked") + ".");
    }

    @Override public void onDisable() { try { if (db != null && !db.isClosed()) db.close(); } catch (SQLException ignored) {} }

    /**
     * Returns a live MariaDB connection. The plugin keeps one connection for its
     * synchronous database operations, but MariaDB or the network may close it
     * while the server is running. Validate it before use and transparently
     * reconnect when it is no longer usable.
     */
    private synchronized Connection database() throws SQLException {
        if (db != null) {
            try {
                if (!db.isClosed() && db.isValid(2)) return db;
            } catch (SQLException ignored) {
                // A failed validation means the current connection must be replaced.
            }
            try { db.close(); } catch (SQLException ignored) {}
            db = null;
        }

        String url = "jdbc:mariadb://" + getConfig().getString("database.host", "127.0.0.1") + ":"
                + getConfig().getInt("database.port", 3306) + "/"
                + getConfig().getString("database.name", "realsmp")
                + "?useSsl=" + getConfig().getBoolean("database.use-ssl", false);
        Properties properties = new Properties();
        properties.setProperty("user", getConfig().getString("database.username", "realsmp"));
        properties.setProperty("password", getConfig().getString("database.password", "CHANGE_ME"));

        Connection replacement = new org.mariadb.jdbc.Driver().connect(url, properties);
        if (replacement == null) throw new SQLException("MariaDB driver returned null connection");
        db = replacement;
        getLogger().info("MariaDB connection restored.");
        return db;
    }

    private void hookVault() {
        try {
            Class<?> type = Class.forName("net.milkbowl.vault.economy.Economy");
            Object registration = Bukkit.getServicesManager().getRegistration(type);
            if (registration != null) vaultEconomy = registration.getClass().getMethod("getProvider").invoke(registration);
        } catch (Throwable ignored) { vaultEconomy = null; }
    }

    private void loadShops() throws SQLException {
        Map<Long,Boolean> hologramSettings=new HashMap<>();
        try(PreparedStatement hp=database().prepareStatement("SELECT shop_id,enabled FROM signshop_holograms_v1");ResultSet hr=hp.executeQuery()){while(hr.next())hologramSettings.put(hr.getLong(1),hr.getBoolean(2));}
        try (PreparedStatement ps=database().prepareStatement("SELECT * FROM signshop_shops_v2"); ResultSet rs=ps.executeQuery()) {
            while(rs.next()) {
                Shop s = new Shop(rs.getLong("id"),rs.getString("shop_key"),rs.getString("sign_key"),rs.getString("world_name"),
                        rs.getInt("sx"),rs.getInt("sy"),rs.getInt("sz"),rs.getInt("cx"),rs.getInt("cy"),rs.getInt("cz"),
                        UUID.fromString(rs.getString("owner_uuid")),rs.getString("owner_name"),decodeItem(rs.getString("item_data")),
                        rs.getInt("amount"),rs.getLong("price"));
                s.hologramEnabled=hologramSettings.getOrDefault(s.id,true);
                shops.put(s.signKey,s);
                Bukkit.getScheduler().runTask(this,()->refreshVisuals(s));
            }
        }
    }

    private static String key(Location l) { return l.getWorld().getName()+":"+l.getBlockX()+":"+l.getBlockY()+":"+l.getBlockZ(); }
    private Location loc(Shop s, boolean sign) {
        World w=Bukkit.getWorld(s.world); if(w==null)return null;
        return new Location(w,sign?s.sx:s.cx,sign?s.sy:s.cy,sign?s.sz:s.cz);
    }
    private String encodeItem(ItemStack item) { return Base64.getEncoder().encodeToString(item.serializeAsBytes()); }
    private ItemStack decodeItem(String data) { return ItemStack.deserializeBytes(Base64.getDecoder().decode(data)); }

    private Shop bySign(Block b) { return shops.get(key(b.getLocation())); }
    private Shop byContainer(Block b) {
        for (Shop s : shops.values()) {
            if (s.world.equals(b.getWorld().getName()) && s.cx == b.getX()
                    && s.cy == b.getY() && s.cz == b.getZ()) return s;
        }
        return null;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] a) {
        if (!(sender instanceof Player p)) { sender.sendMessage("Players only."); return true; }
        if(a.length==0){ help(p); return true; }
        if(a[0].equalsIgnoreCase("admin")) { admin(p,Arrays.copyOfRange(a,1,a.length)); return true; }
        switch(a[0].toLowerCase(Locale.ROOT)) {
            case "reload" -> reloadPluginConfig(p);
            case "hologram" -> hologramCommand(p,a);
            case "create" -> create(p);
            case "info" -> info(p);
            case "price" -> { if(a.length!=2){msg(p,"Usage: /sign_shop price <amount>", "messages.custom.usage_sign_shop_price");break;} updatePrice(p,a[1]); }
            case "amount" -> { if(a.length!=2){msg(p,"Usage: /sign_shop amount <amount>", "messages.custom.usage_sign_shop_amount");break;} updateAmount(p,a[1]); }
            case "item" -> updateItem(p);
            case "addmember" -> roleCommand(p,a,"MEMBER",true);
            case "removemember" -> roleCommand(p,a,"MEMBER",false);
            case "addcoowner" -> roleCommand(p,a,"COOWNER",true);
            case "removecoowner" -> roleCommand(p,a,"COOWNER",false);
            case "transfer" -> transfer(p,a);
            case "delete" -> delete(p);
            default -> help(p);
        }
        return true;
    }

    private void help(Player p) { sendConfiguredLines(p,"messages.help"); }
    private void adminHelp(Player p) { sendConfiguredLines(p,"messages.admin-help"); }
    /**
     * Supports Adventure MiniMessage plus Minecraft legacy and hex color syntax:
     * &a / §a, &#RRGGBB, §#RRGGBB, &x&F&F&5&5&C&C and §x§F§F§5§5&C&C.
     */
    private Component messageComponent(String raw) {
        String input = raw == null ? "" : raw;
        Pattern expandedHex = Pattern.compile("(?i)[&§]x(?:[&§][0-9a-f]){6}");
        Matcher expanded = expandedHex.matcher(input);
        StringBuffer expandedOut = new StringBuffer();
        while (expanded.find()) {
            String hex = expanded.group().replaceAll("(?i)[&§x]", "");
            expanded.appendReplacement(expandedOut, Matcher.quoteReplacement("<#" + hex + ">"));
        }
        expanded.appendTail(expandedOut);
        input = expandedOut.toString();

        Pattern compactHex = Pattern.compile("(?i)[&§]#([0-9a-f]{6})");
        Matcher compact = compactHex.matcher(input);
        StringBuffer compactOut = new StringBuffer();
        while (compact.find()) compact.appendReplacement(compactOut, Matcher.quoteReplacement("<#" + compact.group(1) + ">"));
        compact.appendTail(compactOut);
        input = compactOut.toString();

        Map<Character,String> legacy = Map.ofEntries(
                Map.entry('0',"black"), Map.entry('1',"dark_blue"), Map.entry('2',"dark_green"),
                Map.entry('3',"dark_aqua"), Map.entry('4',"dark_red"), Map.entry('5',"dark_purple"),
                Map.entry('6',"gold"), Map.entry('7',"gray"), Map.entry('8',"dark_gray"),
                Map.entry('9',"blue"), Map.entry('a',"green"), Map.entry('b',"aqua"),
                Map.entry('c',"red"), Map.entry('d',"light_purple"), Map.entry('e',"yellow"),
                Map.entry('f',"white"), Map.entry('k',"obfuscated"), Map.entry('l',"bold"),
                Map.entry('m',"strikethrough"), Map.entry('n',"underlined"), Map.entry('o',"italic"),
                Map.entry('r',"reset"));
        Matcher codes = Pattern.compile("(?i)[&§]([0-9a-fk-or])").matcher(input);
        StringBuffer legacyOut = new StringBuffer();
        while (codes.find()) {
            String tag = legacy.get(Character.toLowerCase(codes.group(1).charAt(0)));
            codes.appendReplacement(legacyOut, Matcher.quoteReplacement("<" + tag + ">"));
        }
        codes.appendTail(legacyOut);
        try {
            return MiniMessage.miniMessage().deserialize(legacyOut.toString());
        } catch (Exception ex) {
            getLogger().warning("Invalid MiniMessage format in config or item name: " + ex.getMessage());
            return Component.text(raw == null ? "" : raw);
        }
    }
    private void msg(CommandSender p,String s){msg(p,s,null,Collections.emptyMap());}
    private void msg(CommandSender p,String fallback,String path){msg(p,fallback,path,Collections.emptyMap());}
    private void msg(CommandSender p,String fallback,String path,Map<String,String> placeholders){
        String text=path==null?fallback:getConfig().getString(path,fallback);
        text=replacePlaceholders(text,placeholders);
        p.sendMessage(messageComponent(getConfig().getString("messages.prefix","&d[SignShop] &f")+text));
    }
    private void sendConfiguredLines(Player p,String path){for(String line:getConfig().getStringList(path))msg(p,line);}
    private Shop targeted(Player p) {
        var hit=p.rayTraceBlocks(7);
        if(hit==null||hit.getHitBlock()==null)return null;
        Block b=hit.getHitBlock();
        Shop s=bySign(b);
        if(s==null) for(BlockFace f:BlockFace.values()) { s=bySign(b.getRelative(f)); if(s!=null)break; }
        if(s==null)sendConfiguredLines(p,"messages.no-shop-target");
        return s;
    }
    private Block targetSign(Player p) {
        var hit=p.rayTraceBlocks(7);
        return hit==null?null:hit.getHitBlock();
    }
    private void create(Player p) {
        Block signBlock=targetSign(p);
        if(signBlock==null||!(signBlock.getState() instanceof Sign)) {sendConfiguredLines(p,"messages.create-look-at-sign");return;}
        Block container=null;
        for(BlockFace f:BlockFace.values()) { Block n=signBlock.getRelative(f); if(n.getState() instanceof Container){container=n;break;} }
        if(container==null){msg(p,"The sign must be attached to a chest or barrel.", "messages.custom.the_sign_must_be_attached_to_a_chest_or_barrel");return;}
        if(!(container.getState() instanceof Chest || container.getType()==Material.BARREL)){msg(p,"Only chests and barrels are supported.", "messages.custom.only_chests_and_barrels_are_supported");return;}
        if(bySign(signBlock)!=null||byContainer(container)!=null){msg(p,"This sign or container already belongs to a shop.", "messages.custom.this_sign_or_container_already_belongs_to_a_shop");return;}
        ItemStack held=p.getInventory().getItemInMainHand();
        if(held.getType().isAir()){sendConfiguredLines(p,"messages.create-hold-item");return;}
        int limit=shopLimit(p);
        long owned=shops.values().stream().filter(s->s.owner.equals(p.getUniqueId())).count();
        if(owned>=limit&&!p.hasPermission("signshop.admin")){msg(p,"Your shop limit is "+limit+".","messages.custom.shop-limit-reached",Map.of("{limit}",String.valueOf(limit)));return;}
        try {
            String sk=key(signBlock.getLocation()), ck=key(container.getLocation());
            try(PreparedStatement ps=database().prepareStatement("INSERT INTO signshop_shops_v2(shop_key,sign_key,world_name,sx,sy,sz,cx,cy,cz,owner_uuid,owner_name,item_data,item_type,amount,price) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",Statement.RETURN_GENERATED_KEYS)){
                int i=1; ps.setString(i++,ck);ps.setString(i++,sk);ps.setString(i++,container.getWorld().getName());
                ps.setInt(i++,signBlock.getX());ps.setInt(i++,signBlock.getY());ps.setInt(i++,signBlock.getZ());
                ps.setInt(i++,container.getX());ps.setInt(i++,container.getY());ps.setInt(i++,container.getZ());
                ps.setString(i++,p.getUniqueId().toString());ps.setString(i++,p.getName());ps.setString(i++,encodeItem(held.asOne()));
                ps.setString(i++,held.getType().name());ps.setInt(i++,1);ps.setLong(i,1);ps.executeUpdate();
                try(ResultSet rs=ps.getGeneratedKeys()){rs.next();Shop s=new Shop(rs.getLong(1),ck,sk,container.getWorld().getName(),signBlock.getX(),signBlock.getY(),signBlock.getZ(),container.getX(),container.getY(),container.getZ(),p.getUniqueId(),p.getName(),held.asOne(),1,1);shops.put(sk,s);refreshSign(s);}
            }
            msg(p,"Shop created. Set its price with /sign_shop price <amount> and bundle with /sign_shop amount <n>.", "messages.custom.shop_created_set_its_price_with_sign_shop_price_and_bun");
        }catch(Exception e){msg(p,"Could not create shop: "+e.getMessage(),"messages.custom.shop-create-failed",Map.of("{error}",String.valueOf(e.getMessage())));getLogger().warning(e.toString());}
    }
    private int shopLimit(Player p) {
        if(p.hasPermission("signshop.limit.unlimited"))return Integer.MAX_VALUE;
        int n=getConfig().getInt("shops.default-limit",3);
        for(int i=1;i<=1000;i++)if(p.hasPermission("signshop.limit."+i))n=Math.max(n,i);
        return n;
    }
    private void info(Player p) {
        Shop s=targeted(p); if(s==null)return;
        sendShopInfo(p,s);
    }
    private void sendShopInfo(Player p,Shop s) {
        Location containerLoc=loc(s,false);
        int stock=0;
        if(containerLoc!=null&&containerLoc.getBlock().getState() instanceof Container container)
            for(ItemStack stack:container.getInventory().getContents())if(stack!=null&&stack.isSimilar(s.item))stock+=stack.getAmount();
        String itemName=itemDisplayName(s),enchants="None";
        ItemMeta meta=s.item.getItemMeta();
        if(meta!=null&&meta.hasEnchants()) {
            List<String> values=new ArrayList<>();
            meta.getEnchants().forEach((enchantment,level)->values.add(prettyKey(enchantment.getKey().getKey())+" "+roman(level)));
            enchants=String.join(", ",values);
        }
        Map<String,String> values=new LinkedHashMap<>();
        values.put("{owner}",s.ownerName);values.put("{item}",itemName);values.put("{type}",prettyKey(s.item.getType().name()));
        values.put("{stock}",String.valueOf(stock));values.put("{amount}",String.valueOf(s.amount));values.put("{price}",String.valueOf(s.price));
        values.put("{enchants}",enchants);
        values.put("{shop_id}",String.valueOf(s.id));values.put("{role}",role(s,p.getUniqueId()));
        for(String line:getConfig().getStringList("messages.shop-info"))p.sendMessage(messageComponent(replacePlaceholders(line,values)));
    }
    private String replacePlaceholders(String line,Map<String,String> values) {
        String out=line;for(var entry:values.entrySet())out=out.replace(entry.getKey(),entry.getValue());return out;
    }
    private String prettyKey(String raw) {
        String[] parts=raw.toLowerCase(Locale.ROOT).replace('_',' ').split(" ");
        StringBuilder out=new StringBuilder();
        for(String part:parts)if(!part.isEmpty())out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1)).append(' ');
        return out.toString().trim();
    }
    private String roman(int number) {
        if(number<=0)return String.valueOf(number);
        int[] nums={1000,900,500,400,100,90,50,40,10,9,5,4,1};
        String[] symbols={"M","CM","D","CD","C","XC","L","XL","X","IX","V","IV","I"};
        StringBuilder out=new StringBuilder();
        for(int i=0;i<nums.length;i++)while(number>=nums[i]){out.append(symbols[i]);number-=nums[i];}
        return out.toString();
    }
    private String role(Shop s,UUID id) {
        if(s.owner.equals(id))return "OWNER";
        try(PreparedStatement ps=database().prepareStatement("SELECT role_name FROM signshop_roles_v2 WHERE shop_id=? AND player_uuid=?")){ps.setLong(1,s.id);ps.setString(2,id.toString());try(ResultSet rs=ps.executeQuery()){return rs.next()?rs.getString(1):"NONE";}}catch(Exception e){return "NONE";}
    }
    private boolean manager(Player p,Shop s) {
        String r=role(s,p.getUniqueId());
        if(p.hasPermission("signshop.admin")||r.equals("OWNER")||r.equals("COOWNER"))return true;
        msg(p,"Only the shop Owner or Co-Owner can manage it.", "messages.custom.only_the_shop_owner_or_co_owner_can_manage_it");return false;
    }
    private void updatePrice(Player p,String raw) {
        Shop s=targeted(p);if(s==null||!manager(p,s))return;
        try{long n=Long.parseLong(raw),min=getConfig().getLong("shops.price.minimum",1),max=getConfig().getLong("shops.price.maximum",1000000);
            if(n<min||n>max){msg(p,"Price must be between "+min+" and "+max+".","messages.custom.price-out-of-range",Map.of("{min}",String.valueOf(min),"{max}",String.valueOf(max)));return;}s.price=n;saveShop(s);refreshSign(s);msg(p,"Shop price updated.", "messages.custom.shop_price_updated");}
        catch(Exception e){msg(p,"Enter a whole number.", "messages.custom.enter_a_whole_number");}
    }
    private void updateAmount(Player p,String raw) {
        Shop s=targeted(p);if(s==null||!manager(p,s))return;
        try{int n=Integer.parseInt(raw);if(n<1||n>s.item.getMaxStackSize()){msg(p,"Amount must be between 1 and "+s.item.getMaxStackSize()+".","messages.custom.amount-out-of-range",Map.of("{max}",String.valueOf(s.item.getMaxStackSize())));return;}s.amount=n;saveShop(s);refreshSign(s);msg(p,"Bundle amount updated.", "messages.custom.bundle_amount_updated");}
        catch(Exception e){msg(p,"Enter a whole number.", "messages.custom.enter_a_whole_number");}
    }
    private void updateItem(Player p) {
        Shop s=targeted(p);if(s==null||!manager(p,s))return;
        ItemStack held=p.getInventory().getItemInMainHand();if(held.getType().isAir()){msg(p,"Hold the product item.", "messages.custom.hold_the_product_item");return;}
        ItemStack previousItem=s.item;int previousAmount=s.amount;
        s.item=held.asOne();s.amount=Math.min(s.amount,s.item.getMaxStackSize());
        try{saveShop(s);}catch(SQLException ex){s.item=previousItem;s.amount=previousAmount;msg(p,"Database error; product was not changed.", "messages.custom.database_error_product_was_not_changed");getLogger().warning("Could not update shop product: "+ex.getMessage());return;}
        refreshSign(s);msg(p,"Shop product updated.", "messages.custom.shop_product_updated");
    }
    private void saveShop(Shop s)throws SQLException {
        try(PreparedStatement ps=database().prepareStatement("UPDATE signshop_shops_v2 SET item_data=?,item_type=?,amount=?,price=? WHERE id=?")){
            ps.setString(1,encodeItem(s.item));ps.setString(2,s.item.getType().name());ps.setInt(3,s.amount);ps.setLong(4,s.price);ps.setLong(5,s.id);ps.executeUpdate();
        }
    }
    private void roleCommand(Player p,String[] a,String role,boolean add) {
        if(a.length!=2){msg(p,"Usage: /sign_shop "+(add?"add":"remove")+role.toLowerCase()+" <player>","messages.custom.role-command-usage",Map.of("{usage}","/sign_shop "+(add?"add":"remove")+role.toLowerCase()+" <player>"));return;}
        Shop s=targeted(p);if(s==null)return;
        if(!p.hasPermission("signshop.admin")&&!s.owner.equals(p.getUniqueId())){msg(p,"Only the Owner can manage the team.", "messages.custom.only_the_owner_can_manage_the_team");return;}
        OfflinePlayer target=Bukkit.getOfflinePlayer(a[1]);if(target.getUniqueId().equals(s.owner)){msg(p,"Owner cannot be added as a team member.", "messages.custom.owner_cannot_be_added_as_a_team_member");return;}
        try(PreparedStatement ps=database().prepareStatement(add?
                "INSERT INTO signshop_roles_v2(shop_id,player_uuid,player_name,role_name) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE player_name=VALUES(player_name),role_name=VALUES(role_name)":
                "DELETE FROM signshop_roles_v2 WHERE shop_id=? AND player_uuid=?")){
            ps.setLong(1,s.id);ps.setString(2,target.getUniqueId().toString());
            if(add){ps.setString(3,a[1]);ps.setString(4,role);}ps.executeUpdate();
            msg(p,add?"Added "+a[1]+" as "+role+".":"Removed "+a[1]+" from the team.",add?"messages.custom.team-player-added":"messages.custom.team-player-removed",Map.of("{player}",a[1],"{role}",role));
        }catch(Exception e){msg(p,"Database error: "+e.getMessage(),"messages.custom.database-error",Map.of("{error}",String.valueOf(e.getMessage())));}
    }
    private void transfer(Player p,String[] a) {
        if(a.length!=2){msg(p,"Usage: /sign_shop transfer <player>", "messages.custom.usage_sign_shop_transfer");return;}
        Shop s=targeted(p);if(s==null)return;
        if(!p.hasPermission("signshop.admin")&&!s.owner.equals(p.getUniqueId())){msg(p,"Only the Owner can transfer this shop.", "messages.custom.only_the_owner_can_transfer_this_shop");return;}
        OfflinePlayer target=Bukkit.getOfflinePlayer(a[1]);
        try{
            database().setAutoCommit(false);
            try(PreparedStatement del=database().prepareStatement("DELETE FROM signshop_roles_v2 WHERE shop_id=? AND player_uuid=?")){del.setLong(1,s.id);del.setString(2,target.getUniqueId().toString());del.executeUpdate();}
            try(PreparedStatement ins=database().prepareStatement("INSERT INTO signshop_roles_v2(shop_id,player_uuid,player_name,role_name) VALUES(?,?,?,'COOWNER') ON DUPLICATE KEY UPDATE role_name='COOWNER'")){ins.setLong(1,s.id);ins.setString(2,s.owner.toString());ins.setString(3,s.ownerName);ins.executeUpdate();}
            try(PreparedStatement up=database().prepareStatement("UPDATE signshop_shops_v2 SET owner_uuid=?,owner_name=? WHERE id=?")){up.setString(1,target.getUniqueId().toString());up.setString(2,a[1]);up.setLong(3,s.id);up.executeUpdate();}
            database().commit();s.owner=target.getUniqueId();s.ownerName=a[1];refreshSign(s);msg(p,"Shop ownership transferred to "+a[1]+".","messages.custom.ownership-transferred",Map.of("{player}",a[1]));
        }catch(Exception e){try{database().rollback();}catch(Exception ignored){}msg(p,"Transfer failed: "+e.getMessage(),"messages.custom.transfer-failed",Map.of("{error}",String.valueOf(e.getMessage())));}
        finally{try{database().setAutoCommit(true);}catch(Exception ignored){}}
    }
    private void delete(Player p) {
        Shop s=targeted(p);if(s==null)return;
        if(!p.hasPermission("signshop.admin")&&!s.owner.equals(p.getUniqueId())){msg(p,"Only the Owner can delete this shop.", "messages.custom.only_the_owner_can_delete_this_shop");return;}
        removeShop(s,true);msg(p,"Shop deleted. Container and its contents were kept.", "messages.custom.shop_deleted_container_and_its_contents_were_kept");
    }
    private void removeShop(Shop s,boolean removeSign) {
        removeHologram(s);
        try(PreparedStatement a=database().prepareStatement("DELETE FROM signshop_roles_v2 WHERE shop_id=?");PreparedStatement b=database().prepareStatement("DELETE FROM signshop_shops_v2 WHERE id=?")){
            a.setLong(1,s.id);a.executeUpdate();b.setLong(1,s.id);b.executeUpdate();
        }catch(Exception e){getLogger().warning("Shop cleanup failed: "+e.getMessage());}
        shops.remove(s.signKey);
        if(removeSign){Location l=loc(s,true);if(l!=null&&l.getBlock().getState() instanceof Sign)l.getBlock().setType(Material.AIR);}
    }
    private boolean hasStock(Shop s) {
        Location l=loc(s,false);if(l==null||!(l.getBlock().getState() instanceof Container c))return false;
        int count=0;for(ItemStack it:c.getInventory().getContents())if(it!=null&&it.isSimilar(s.item))count+=it.getAmount();
        return count>=s.amount;
    }
    private String color(String value){return value==null?"":value;}
    private String itemDisplayName(Shop s){
        ItemMeta meta=s.item.getItemMeta();
        if(meta!=null&&meta.hasDisplayName())return meta.getDisplayName();
        String raw=s.item.getType().name().toLowerCase(Locale.ROOT).replace('_',' ');
        StringBuilder out=new StringBuilder();for(String part:raw.split(" "))out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1)).append(' ');
        return out.toString().trim();
    }
    private NamespacedKey hologramKey(){return new NamespacedKey(this,"shop_id");}
    private String hologramText(Shop s){
        return getConfig().getString("hologram.price.color",color(getConfig().getString("hologram.price-color","&b"))) +
                getConfig().getString("hologram.price.format",getConfig().getString("hologram.price-format","{price} $ per {amount}"))
                        .replace("{price}",String.valueOf(s.price))
                        .replace("{amount}",String.valueOf(s.amount));
    }
    private NamespacedKey hologramTypeKey(){return new NamespacedKey(this,"hologram_type");}
    private boolean tagged(org.bukkit.entity.Entity entity,Shop s,String type){
        var pdc=entity.getPersistentDataContainer();
        return pdc.has(hologramKey(),org.bukkit.persistence.PersistentDataType.LONG)
                && Objects.equals(pdc.get(hologramKey(),org.bukkit.persistence.PersistentDataType.LONG),s.id)
                && type.equals(pdc.get(hologramTypeKey(),org.bukkit.persistence.PersistentDataType.STRING));
    }
    private List<org.bukkit.entity.Entity> hologramEntities(Shop s){
        Location base=loc(s,false);if(base==null)return Collections.emptyList();
        Chunk chunk=base.getWorld().getChunkAt(base.getBlockX()>>4,base.getBlockZ()>>4);
        List<org.bukkit.entity.Entity> found=new ArrayList<>();
        for(org.bukkit.entity.Entity entity:chunk.getEntities())if(tagged(entity,s,"item")||tagged(entity,s,"price"))found.add(entity);
        return found;
    }
    private void refreshVisuals(Shop s){refreshSign(s);refreshHologram(s);}
    private void refreshSign(Shop s) {
        Location l=loc(s,true);if(l==null||!(l.getBlock().getState() instanceof Sign sign))return;
        boolean stock=hasStock(s);
        // Keep the original configured colors, but don't overwrite a color applied
        // by Minecraft's vanilla dye interaction unless the line's text itself changes.
        String[] lines={color(getConfig().getString(stock?"sign.available-text":"sign.unavailable-text",stock?"<green><bold>AVAILABLE</bold></green>":"<red><bold>OUT OF STOCK</bold></red>")),
                color(getConfig().getString("sign.owner-format","<white>{owner}</white>").replace("{owner}",s.ownerName)),
                color(getConfig().getString("sign.item-format","<aqua>{item}</aqua> <gray>x{amount}</gray>").replace("{item}",itemDisplayName(s)).replace("{amount}",String.valueOf(s.amount))),
                color(getConfig().getString("sign.price-color","<gold>"))+color(getConfig().getString("sign.price-format","<bold>{price} Diamonds</bold>").replace("{price}",String.valueOf(s.price)).replace("{amount}",String.valueOf(s.amount)))};
        var front=sign.getSide(Side.FRONT);
        boolean changed=false;
        for(int i=0;i<4;i++){
            Component parsed=messageComponent(lines[i]);
            Component current=front.line(i);
            boolean same=getConfig().getBoolean("sign.preserve-vanilla-dye",true)
                    ? PlainTextComponentSerializer.plainText().serialize(current).equals(PlainTextComponentSerializer.plainText().serialize(parsed))
                    : current.equals(parsed);
            if(!same){front.line(i,parsed);changed=true;}
        }
        if(changed)sign.update(true,false);
    }
    private void applyPriceHologramScale(TextDisplay display){
        float scale=(float)getConfig().getDouble("hologram.price.scale",0.75);
        scale=Math.max(0.1f,Math.min(2.0f,scale));
        display.setTransformation(new Transformation(new org.joml.Vector3f(),new org.joml.Quaternionf(),new org.joml.Vector3f(scale,scale,scale),new org.joml.Quaternionf()));
    }

    private void refreshHologram(Shop s){
        if(!getConfig().getBoolean("hologram.enabled",true)){removeHologram(s);return;}
        Location base=loc(s,false);if(base==null)return;World world=base.getWorld();
        boolean showItem=getConfig().getBoolean("hologram.item.enabled",true),showPrice=s.hologramEnabled&&getConfig().getBoolean("hologram.price.enabled",true);
        Location itemAt=base.clone().add(0.5,getConfig().getDouble("hologram.item.height",1.15),0.5),priceAt=base.clone().add(0.5,getConfig().getDouble("hologram.price.height",1.65),0.5);
        ItemDisplay itemDisplay=null;TextDisplay priceDisplay=null;
        for(org.bukkit.entity.Entity entity:hologramEntities(s)){if(tagged(entity,s,"item")&&entity instanceof ItemDisplay d){if(itemDisplay==null)itemDisplay=d;else d.remove();}if(tagged(entity,s,"price")&&entity instanceof TextDisplay d){if(priceDisplay==null)priceDisplay=d;else d.remove();}}
        final NamespacedKey idKey=hologramKey(),typeKey=hologramTypeKey();
        if(!showItem){if(itemDisplay!=null)itemDisplay.remove();}else{
            if(itemDisplay==null)itemDisplay=world.spawn(itemAt,ItemDisplay.class,d->{d.getPersistentDataContainer().set(idKey,org.bukkit.persistence.PersistentDataType.LONG,s.id);d.getPersistentDataContainer().set(typeKey,org.bukkit.persistence.PersistentDataType.STRING,"item");d.setItemStack(s.item.clone());ItemDisplay.ItemDisplayTransform transform;try{transform=ItemDisplay.ItemDisplayTransform.valueOf(getConfig().getString("hologram.item.display-transform","FIXED").toUpperCase(Locale.ROOT));}catch(Exception ex){transform=ItemDisplay.ItemDisplayTransform.FIXED;}d.setItemDisplayTransform(transform);float scale=(float)getConfig().getDouble("hologram.item.scale",0.65);d.setTransformation(new Transformation(new org.joml.Vector3f(),new org.joml.Quaternionf(),new org.joml.Vector3f(scale,scale,scale),new org.joml.Quaternionf()));d.setBillboard(Display.Billboard.FIXED);d.setRotation((float)getConfig().getDouble("hologram.fixed-yaw",0.0),0f);d.setViewRange((float)getConfig().getDouble("hologram.view-range",1.0));d.setPersistent(true);d.setInvulnerable(true);d.setGravity(false);d.setVisibleByDefault(false);});
            else{itemDisplay.setItemStack(s.item.clone());float scale=(float)getConfig().getDouble("hologram.item.scale",0.65);itemDisplay.setTransformation(new Transformation(new org.joml.Vector3f(),new org.joml.Quaternionf(),new org.joml.Vector3f(scale,scale,scale),new org.joml.Quaternionf()));itemDisplay.setRotation((float)getConfig().getDouble("hologram.fixed-yaw",0.0),0f);if(itemDisplay.getLocation().distanceSquared(itemAt)>0.01)itemDisplay.teleport(itemAt);}
        }
        if(!showPrice){if(priceDisplay!=null)priceDisplay.remove();return;}
        if(priceDisplay==null)priceDisplay=world.spawn(priceAt,TextDisplay.class,d->{d.getPersistentDataContainer().set(idKey,org.bukkit.persistence.PersistentDataType.LONG,s.id);d.getPersistentDataContainer().set(typeKey,org.bukkit.persistence.PersistentDataType.STRING,"price");d.setBillboard(Display.Billboard.FIXED);d.setRotation((float)getConfig().getDouble("hologram.fixed-yaw",0.0),0f);d.setAlignment(TextDisplay.TextAlignment.CENTER);d.setSeeThrough(getConfig().getBoolean("hologram.price.see-through",false));d.setShadowed(getConfig().getBoolean("hologram.price.shadow",true));d.setDefaultBackground(false);d.setPersistent(true);d.setInvulnerable(true);d.setGravity(false);d.setViewRange((float)getConfig().getDouble("hologram.view-range",1.0));d.setVisibleByDefault(false);applyPriceHologramScale(d);d.text(messageComponent(hologramText(s)));});
        else{applyPriceHologramScale(priceDisplay);priceDisplay.text(messageComponent(hologramText(s)));priceDisplay.setRotation((float)getConfig().getDouble("hologram.fixed-yaw",0.0),0f);if(priceDisplay.getLocation().distanceSquared(priceAt)>0.01)priceDisplay.teleport(priceAt);}
    }
    private boolean canSeeHologram(Player player,Location target){
        Location eye=player.getEyeLocation();double distance=eye.distance(target);
        if(distance>getConfig().getDouble("hologram.max-distance",10.0))return false;
        Vector direction=target.toVector().subtract(eye.toVector());
        if(direction.lengthSquared()<0.0001)return true;
        var hit=player.getWorld().rayTraceBlocks(eye,direction.normalize(),distance,FluidCollisionMode.NEVER,true);
        return hit==null||hit.getHitPosition().distanceSquared(eye.toVector())>=Math.max(0,distance-0.25)*Math.max(0,distance-0.25);
    }
    private void updateHologramVisibility(Shop s){
        List<org.bukkit.entity.Entity> entities=hologramEntities(s);if(entities.isEmpty())return;Location target=loc(s,false);if(target==null)return;target.add(0.5,getConfig().getDouble("hologram.item.height",1.15),0.5);
        boolean global=getConfig().getBoolean("hologram.enabled",true),itemEnabled=global&&getConfig().getBoolean("hologram.item.enabled",true),priceEnabled=global&&s.hologramEnabled&&getConfig().getBoolean("hologram.price.enabled",true);
        for(Player player:Bukkit.getOnlinePlayers()){boolean inRange=player.getWorld().equals(target.getWorld())&&canSeeHologram(player,target);for(org.bukkit.entity.Entity entity:entities){boolean enabled=tagged(entity,s,"item")?itemEnabled:priceEnabled;if(enabled&&inRange)player.showEntity(this,entity);else player.hideEntity(this,entity);}}
    }
    private void removeHologramType(Shop s,String type){for(org.bukkit.entity.Entity entity:hologramEntities(s))if(tagged(entity,s,type))entity.remove();}
    private void removeHologram(Shop s){for(org.bukkit.entity.Entity entity:hologramEntities(s))entity.remove();}
    private void reloadPluginConfig(Player p){
        if(!p.hasPermission("signshop.admin")){msg(p,"You do not have permission.", "messages.custom.you_do_not_have_permission");return;}
        // Validate the file before replacing the active configuration. Bukkit's normal
        // reload can otherwise fall back to an empty config after a YAML syntax error.
        File configFile = new File(getDataFolder(), "config.yml");
        try {
            YamlConfiguration validation = new YamlConfiguration();
            validation.load(configFile);
        } catch (Exception ex) {
            getLogger().warning("Config reload rejected; keeping the previous settings. " + ex.getMessage());
            msg(p, "Invalid config.yml. Previous settings are still active. Check YAML syntax and quote text containing '&' or ':' .", "messages.custom.config-invalid");
            return;
        }
        reloadConfig();
        // Defaults are available in memory, but do not save here: /ss reload must
        // never rewrite the user's file or replace their password/custom formatting.
        getConfig().options().copyDefaults(true);
        cooldownSeconds=getConfig().getLong("shops.cooldown.seconds",0);
        for(Shop shop:shops.values())refreshVisuals(shop);
        msg(p,color(getConfig().getString("messages.reload-success","&aSignShop configuration reloaded.")));
    }
    private void hologramCommand(Player p,String[] a){
        if(a.length!=2||!(a[1].equalsIgnoreCase("on")||a[1].equalsIgnoreCase("off"))){msg(p,"Usage: /ss hologram <on|off>", "messages.custom.usage_ss_hologram");return;}
        Shop shop=targeted(p);if(shop==null){msg(p,"Look at the sign of the shop you want to change.", "messages.custom.look_at_the_sign_of_the_shop_you_want_to_change");return;}
        if(!p.hasPermission("signshop.admin")&&!shop.owner.equals(p.getUniqueId())){msg(p,"Only the shop Owner or an admin can change its hologram.", "messages.custom.only_the_shop_owner_or_an_admin_can_change_its_hologram");return;}
        boolean enabled=a[1].equalsIgnoreCase("on");shop.hologramEnabled=enabled;
        try(PreparedStatement ps=database().prepareStatement("INSERT INTO signshop_holograms_v1(shop_id,enabled) VALUES(?,?) ON DUPLICATE KEY UPDATE enabled=VALUES(enabled)")){
            ps.setLong(1,shop.id);ps.setBoolean(2,enabled);ps.executeUpdate();
        }catch(SQLException ex){shop.hologramEnabled=!enabled;msg(p,"Could not save hologram setting.", "messages.custom.could_not_save_hologram_setting");return;}
        if(enabled)refreshHologram(shop);else removeHologramType(shop,"price");
        msg(p,color(getConfig().getString(enabled?"messages.hologram-enabled":"messages.hologram-disabled",enabled?"&aHologram enabled.":"&cHologram disabled.")));
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=false)
    public void interact(PlayerInteractEvent e) {
        if(e.getClickedBlock()==null)return;
        Player p=e.getPlayer();Block b=e.getClickedBlock();
        if(e.getAction()==org.bukkit.event.block.Action.LEFT_CLICK_BLOCK) {
            Shop clickedShop=bySign(b);
            if(clickedShop!=null&&e.getHand()==org.bukkit.inventory.EquipmentSlot.HAND)sendShopInfo(p,clickedShop);
            return;
        }
        if(e.getAction()!=org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK)return;
        Shop signShop=bySign(b);
        if(signShop!=null){
            if(e.getHand()!=org.bukkit.inventory.EquipmentSlot.HAND)return;
            Material held=p.getInventory().getItemInMainHand().getType();
            if(held.name().endsWith("_DYE")||held==Material.GLOW_INK_SAC||held==Material.INK_SAC)return;
            e.setCancelled(true);purchase(p,signShop);return;
        }
        Shop chestShop=byContainer(b);
        if(chestShop!=null&&!p.hasPermission("signshop.admin")&&role(chestShop,p.getUniqueId()).equals("NONE")){e.setCancelled(true);msg(p,"This shop container is protected.", "messages.custom.this_shop_container_is_protected");}
    }
    private void purchase(Player buyer,Shop s) {
        // Administrators may purchase from any shop, including one they own or manage.
        if(!buyer.hasPermission("signshop.admin")) {
            String buyerRole=role(s,buyer.getUniqueId());
            if(buyerRole.equals("OWNER")||buyerRole.equals("COOWNER")||buyerRole.equals("MEMBER")) {
                msg(buyer,"Your shop team cannot buy from this shop.", "messages.custom.your_shop_team_cannot_buy_from_this_shop");
                return;
            }
        }
        if(vaultEconomy==null){hookVault();if(vaultEconomy==null){msg(buyer,"Vault economy provider is unavailable.", "messages.custom.vault_economy_provider_is_unavailable");return;}}
        String cd=String.valueOf(s.id);long now=System.currentTimeMillis();
        if(cooldownSeconds>0&&cooldowns.getOrDefault(cd,0L)>now){msg(buyer,"This shop is on cooldown.", "messages.custom.this_shop_is_on_cooldown");return;}
        Location cl=loc(s,false);if(cl==null||!(cl.getBlock().getState() instanceof Container container)){msg(buyer,"Shop container is unavailable.", "messages.custom.shop_container_is_unavailable");return;}
        Inventory inv=container.getInventory();
        int remaining=s.amount;
        for(ItemStack it:inv.getContents())if(it!=null&&it.isSimilar(s.item))remaining-=it.getAmount();
        if(remaining>0){msg(buyer,"Not enough stock for one full bundle.", "messages.custom.not_enough_stock_for_one_full_bundle");return;}
        Inventory simulated=Bukkit.createInventory(null,inv.getSize());
        simulated.setContents(cloneContents(inv.getContents()));
        removeItems(simulated,s.item,s.amount);
        ItemStack diamonds=new ItemStack(Material.DIAMOND,(int)Math.min(Integer.MAX_VALUE,s.price));
        if(s.price>Integer.MAX_VALUE){msg(buyer,"Price is too high for physical Diamond payout.", "messages.custom.price_is_too_high_for_physical_diamond_payout");return;}
        Map<Integer,ItemStack> overflow=simulated.addItem(diamonds);
        if(!overflow.isEmpty()){msg(buyer,"Shop chest has no room for the Diamond payment. Purchase cancelled.", "messages.custom.shop_chest_has_no_room_for_the_diamond_payment_purchase");return;}
        if(!vaultHas(buyer,s.price)){msg(buyer,"You do not have enough virtual Diamonds.", "messages.custom.you_do_not_have_enough_virtual_diamonds");return;}
        ItemStack[] originalContents=cloneContents(inv.getContents());
        long transactionId;
        try(PreparedStatement ps=database().prepareStatement("INSERT INTO signshop_transactions_v2(shop_id,buyer_uuid,buyer_name,owner_uuid,owner_name,item_type,quantity,price,item_data) VALUES(?,?,?,?,?,?,?,?,?)",Statement.RETURN_GENERATED_KEYS)){
            ps.setLong(1,s.id);ps.setString(2,buyer.getUniqueId().toString());ps.setString(3,buyer.getName());ps.setString(4,s.owner.toString());ps.setString(5,s.ownerName);ps.setString(6,s.item.getType().name());ps.setInt(7,s.amount);ps.setLong(8,s.price);ps.setString(9,encodeItem(s.item.clone()));ps.executeUpdate();
            try(ResultSet keys=ps.getGeneratedKeys()){if(!keys.next())throw new SQLException("No transaction id returned");transactionId=keys.getLong(1);}
        }catch(Exception ex){msg(buyer,"Could not record this purchase. Nothing was charged.", "messages.custom.could_not_record_this_purchase_nothing_was_charged");getLogger().severe("Transaction logging failed: "+ex.getMessage());return;}
        if(!vaultWithdraw(buyer,s.price)){deleteTransaction(transactionId);msg(buyer,"Payment failed. No items were changed.", "messages.custom.payment_failed_no_items_were_changed");return;}
        try {
            inv.setContents(cloneContents(simulated.getContents()));
            Map<Integer,ItemStack> buyerOverflow=buyer.getInventory().addItem(bundle(s.item,s.amount));
            for(ItemStack it:buyerOverflow.values())buyer.getWorld().dropItemNaturally(buyer.getLocation(),it);
            cooldowns.put(cd,now+cooldownSeconds*1000L);
            msg(buyer,"Purchased "+s.amount+"x "+s.item.getType()+" for "+s.price+" virtual Diamonds. Physical Diamonds paid into the shop chest.","messages.custom.purchase-success",Map.of("{amount}",String.valueOf(s.amount),"{item}",itemDisplayName(s),"{price}",String.valueOf(s.price)));
        } catch(Exception ex) {
            inv.setContents(originalContents);
            vaultDeposit(buyer,s.price);
            deleteTransaction(transactionId);
            msg(buyer,"Purchase failed and your virtual Diamonds were refunded. Contact staff if anything looks wrong.", "messages.custom.purchase_failed_and_your_virtual_diamonds_were_refunded");
            getLogger().severe("Purchase mutation failed; attempted rollback: "+ex.getMessage());
        }
    }
    private void deleteTransaction(long id) {
        try(PreparedStatement ps=database().prepareStatement("DELETE FROM signshop_transactions_v2 WHERE id=?")){ps.setLong(1,id);ps.executeUpdate();}
        catch(Exception e){getLogger().severe("Could not remove rolled-back transaction "+id+": "+e.getMessage());}
    }
    private ItemStack bundle(ItemStack prototype,int amount) {
        ItemStack result=prototype.clone();result.setAmount(amount);return result;
    }
    private ItemStack[] cloneContents(ItemStack[] src){ItemStack[] out=new ItemStack[src.length];for(int i=0;i<src.length;i++)out[i]=src[i]==null?null:src[i].clone();return out;}
    private void removeItems(Inventory inv,ItemStack type,int amount){for(int i=0;i<inv.getSize()&&amount>0;i++){ItemStack it=inv.getItem(i);if(it!=null&&it.isSimilar(type)){int take=Math.min(amount,it.getAmount());it.setAmount(it.getAmount()-take);if(it.getAmount()==0)inv.setItem(i,null);amount-=take;}}}
    private boolean vaultHas(Player p,long amount){try{return (boolean)vaultEconomy.getClass().getMethod("has",OfflinePlayer.class,double.class).invoke(vaultEconomy,p,(double)amount);}catch(Exception e){return false;}}
    private boolean vaultWithdraw(Player p,long amount){try{Object r=vaultEconomy.getClass().getMethod("withdrawPlayer",OfflinePlayer.class,double.class).invoke(vaultEconomy,p,(double)amount);return (boolean)r.getClass().getMethod("transactionSuccess").invoke(r);}catch(Exception e){getLogger().warning("Vault withdraw error: "+e);return false;}}
    private void vaultDeposit(Player p,long amount){try{vaultEconomy.getClass().getMethod("depositPlayer",OfflinePlayer.class,double.class).invoke(vaultEconomy,p,(double)amount);}catch(Exception e){getLogger().severe("Vault refund failed: "+e);}}

    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void breakBlock(BlockBreakEvent e) {
        Block b=e.getBlock();Shop s=bySign(b);
        if(s!=null){
            String r=role(s,e.getPlayer().getUniqueId());
            if(e.getPlayer().hasPermission("signshop.admin")||r.equals("OWNER")||r.equals("COOWNER")){removeShop(s,false);msg(e.getPlayer(),"Shop sign removed; container and contents kept.");}
            else {e.setCancelled(true);msg(e.getPlayer(),"You cannot break this shop sign.");}
            return;
        }
        s=byContainer(b);
        if(s!=null&&!e.getPlayer().hasPermission("signshop.admin")){e.setCancelled(true);msg(e.getPlayer(),"Only an admin can break a shop container.");}
        else if(s!=null)removeShop(s,false);
    }
    @EventHandler public void explosions(EntityExplodeEvent e){e.blockList().removeIf(b->bySign(b)!=null||byContainer(b)!=null);}
    private void admin(Player p,String[] a) {
        if(!p.hasPermission("signshop.admin")){msg(p,"You do not have permission.", "messages.custom.you_do_not_have_permission");return;}
        if(a.length==0){adminHelp(p);return;}
        try {
            switch(a[0].toLowerCase(Locale.ROOT)){
                case "cooldown"->{if(a.length!=2)break;cooldownSeconds=Math.max(0,Long.parseLong(a[1]));getConfig().set("shops.cooldown.seconds",cooldownSeconds);saveConfig();msg(p,"Shared per-shop cooldown set to "+cooldownSeconds+" seconds.","messages.custom.cooldown-updated",Map.of("{seconds}",String.valueOf(cooldownSeconds)));}
                case "price"->{if(a.length!=3)break;long min=Long.parseLong(a[1]),max=Long.parseLong(a[2]);if(min<1||max<min)break;getConfig().set("shops.price.minimum",min);getConfig().set("shops.price.maximum",max);saveConfig();msg(p,"Global price range updated.", "messages.custom.global_price_range_updated");}
                case "delete"->{if(a.length!=2)break;long id=Long.parseLong(a[1]);Shop s=shops.values().stream().filter(x->x.id==id).findFirst().orElse(null);if(s==null){msg(p,"Shop ID not found.", "messages.custom.shop_id_not_found");break;}removeShop(s,true);msg(p,"Shop #"+id+" deleted.","messages.custom.shop-deleted",Map.of("{shop_id}",String.valueOf(id)));}
                case "stats"->stats(p,a,false);
                case "history"->stats(p,a,true);
                default->adminHelp(p);
            }
        }catch(Exception ex){msg(p,"Invalid arguments. Use /sign_shop admin.", "messages.custom.invalid_arguments_use_sign_shop_admin");}
    }
    private String formatHistoryDate(Timestamp timestamp) {
        if(timestamp==null)return "";
        try{return timestamp.toLocalDateTime().format(DateTimeFormatter.ofPattern(getConfig().getString("history.date-format","yyyy-MM-dd HH:mm:ss"),Locale.ROOT));}
        catch(Exception ex){return timestamp.toString();}
    }
    private void stats(Player p,String[] a,boolean history)throws Exception {
        if(a.length<2||(!history&&a.length!=2)||a.length>3){msg(p,"Usage: /ss admin "+(history?"history":"stats")+" <player>"+(history?" [page]":""),"messages.custom.admin-player-command-usage",Map.of("{action}",history?"history":"stats"));return;}
        OfflinePlayer target=Bukkit.getOfflinePlayer(a[1]);
        if(!history){try(PreparedStatement ps=database().prepareStatement("SELECT COUNT(*) c,COALESCE(SUM(price),0) total,COALESCE(SUM(quantity),0) items FROM signshop_transactions_v2 WHERE owner_uuid=?")){ps.setString(1,target.getUniqueId().toString());try(ResultSet rs=ps.executeQuery()){if(rs.next())msg(p,a[1]+": sales="+rs.getLong("c")+", Diamonds="+rs.getLong("total")+", items="+rs.getLong("items"),"messages.custom.player-sales-stats",Map.of("{player}",a[1],"{sales}",String.valueOf(rs.getLong("c")),"{diamonds}",String.valueOf(rs.getLong("total")),"{items}",String.valueOf(rs.getLong("items"))));}}return;}
        int page=1;try{if(a.length==3)page=Math.max(1,Integer.parseInt(a[2]));}catch(NumberFormatException ex){msg(p,"Page must be a positive number.", "messages.custom.page_must_be_a_positive_number");return;}
        int pageSize=Math.max(1,Math.min(50,getConfig().getInt("history.page-size",8)));String uuid=target.getUniqueId().toString();long total=0;
        try(PreparedStatement count=database().prepareStatement("SELECT COUNT(*) FROM signshop_transactions_v2 WHERE owner_uuid=? OR buyer_uuid=?")){count.setString(1,uuid);count.setString(2,uuid);try(ResultSet rs=count.executeQuery()){if(rs.next())total=rs.getLong(1);}}
        int pages=Math.max(1,(int)Math.ceil((double)total/pageSize));if(page>pages)page=pages;
        String header=getConfig().getString("messages.history.header","<gradient:#ff55cc:#ffffff>SignShop History</gradient> <gray>|</gray> <white>{player}</white> <gray>({page}/{pages})</gray>");
        p.sendMessage(messageComponent(replacePlaceholders(header,Map.of("{player}",a[1],"{page}",String.valueOf(page),"{pages}",String.valueOf(pages),"{total}",String.valueOf(total)))));
        if(total==0){sendConfiguredLines(p,"messages.history.empty");return;}
        try(PreparedStatement ps=database().prepareStatement("SELECT id,created_at,item_type,item_data,quantity,price,buyer_name,owner_name,buyer_uuid,owner_uuid FROM signshop_transactions_v2 WHERE owner_uuid=? OR buyer_uuid=? ORDER BY id DESC LIMIT ? OFFSET ?")){
            ps.setString(1,uuid);ps.setString(2,uuid);ps.setInt(3,pageSize);ps.setInt(4,(page-1)*pageSize);
            try(ResultSet rs=ps.executeQuery()){while(rs.next()){
                String action=uuid.equals(rs.getString("buyer_uuid"))?getConfig().getString("messages.history.action-buy","BUY"):getConfig().getString("messages.history.action-sell","SELL");String item=rs.getString("item_type"),data=rs.getString("item_data");
                if(data!=null&&!data.isBlank())try{ItemStack snapshot=decodeItem(data);ItemMeta meta=snapshot.getItemMeta();item=meta!=null&&meta.hasDisplayName()?meta.getDisplayName():prettyKey(snapshot.getType().name());if(meta!=null&&meta.hasEnchants()){List<String> ench=new ArrayList<>();meta.getEnchants().forEach((e,l)->ench.add(prettyKey(e.getKey().getKey())+" "+roman(l)));item+=" ["+String.join(", ",ench)+"]";}}catch(Exception ignored){}
                Map<String,String> v=new LinkedHashMap<>();v.put("{id}",String.valueOf(rs.getLong("id")));v.put("{date}",formatHistoryDate(rs.getTimestamp("created_at")));v.put("{action}",action);v.put("{item}",item);v.put("{type}",rs.getString("item_type"));v.put("{quantity}",String.valueOf(rs.getInt("quantity")));v.put("{price}",String.valueOf(rs.getLong("price")));v.put("{buyer}",rs.getString("buyer_name"));v.put("{seller}",rs.getString("owner_name"));
                p.sendMessage(messageComponent(replacePlaceholders(getConfig().getString("messages.history.entry","<gray>#{id}</gray> <white>{action}</white> <yellow>{item} x{quantity}</yellow> <gold>{price} Diamonds</gold> <dark_gray>{date}</dark_gray>"),v)));
            }}
        }
        Component prev=page>1?messageComponent("« "+getConfig().getString("messages.history.previous","Previous")).clickEvent(ClickEvent.runCommand("/ss admin history "+a[1]+" "+(page-1))):Component.empty();
        Component next=page<pages?messageComponent(getConfig().getString("messages.history.next","Next")+" »").clickEvent(ClickEvent.runCommand("/ss admin history "+a[1]+" "+(page+1))):Component.empty();
        p.sendMessage(messageComponent(getConfig().getString("messages.history.footer","<gray>Page {page}/{pages} • {total} records</gray>").replace("{page}",String.valueOf(page)).replace("{pages}",String.valueOf(pages)).replace("{total}",String.valueOf(total))).append(Component.space()).append(prev).append(Component.space()).append(next));
    }
    private List<String> completions(String[] a) {
        if(a.length==1)return filterCompletions(Arrays.asList("create","info","item","amount","price","hologram","reload","addmember","removemember","addcoowner","removecoowner","transfer","delete","admin"),a[0]);
        if(a.length==2&&a[0].equalsIgnoreCase("hologram"))return filterCompletions(Arrays.asList("on","off"),a[1]);
        if(a.length==2&&a[0].equalsIgnoreCase("admin"))return filterCompletions(Arrays.asList("price","cooldown","stats","history","delete"),a[1]);
        if(a.length==2&&(a[0].equalsIgnoreCase("addmember")||a[0].equalsIgnoreCase("removemember")||a[0].equalsIgnoreCase("addcoowner")||a[0].equalsIgnoreCase("removecoowner")||a[0].equalsIgnoreCase("transfer")))return playerCompletions(a[1]);
        if(a.length==3&&a[0].equalsIgnoreCase("admin")&&(a[1].equalsIgnoreCase("history")||a[1].equalsIgnoreCase("stats")))return playerCompletions(a[2]);
        if(a.length==3&&a[0].equalsIgnoreCase("admin")&&a[1].equalsIgnoreCase("history"))return Collections.emptyList();
        return Collections.emptyList();
    }

    private List<String> filterCompletions(Collection<String> options,String token) {
        String prefix=token==null?"":token.toLowerCase(Locale.ROOT);
        return options.stream().filter(x->x.toLowerCase(Locale.ROOT).startsWith(prefix)).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    private List<String> playerCompletions(String token) {
        // Only suggest players who are currently online.
        List<String> names=new ArrayList<>();
        for(Player online:Bukkit.getOnlinePlayers())names.add(online.getName());
        return filterCompletions(names,token);
    }

    private static final class Shop {
        boolean hologramEnabled=true;
        final long id; final String containerKey,signKey,world; final int sx,sy,sz,cx,cy,cz;
        UUID owner; String ownerName; ItemStack item; int amount; long price;
        Shop(long id,String containerKey,String signKey,String world,int sx,int sy,int sz,int cx,int cy,int cz,UUID owner,String ownerName,ItemStack item,int amount,long price){
            this.id=id;this.containerKey=containerKey;this.signKey=signKey;this.world=world;this.sx=sx;this.sy=sy;this.sz=sz;this.cx=cx;this.cy=cy;this.cz=cz;this.owner=owner;this.ownerName=ownerName;this.item=item;this.amount=amount;this.price=price;
        }
    }
}