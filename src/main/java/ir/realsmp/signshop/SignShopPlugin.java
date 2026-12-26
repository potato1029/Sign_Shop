package ir.realsmp.signshop;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.Sign;
import org.bukkit.block.Chest;
import org.bukkit.block.BlockFace;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Display;
import org.bukkit.util.Vector;
import org.bukkit.FluidCollisionMode;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class SignShopPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private Connection db;
    private final Map<String, Shop> shops = new ConcurrentHashMap<>();
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
    private Object vaultEconomy;
    private long cooldownSeconds;

    @Override public void onEnable() {
        saveDefaultConfig();
        try {
            Class.forName("org.mariadb.jdbc.Driver");
            String url = "jdbc:mariadb://" + getConfig().getString("database.host","127.0.0.1") + ":" +
                    getConfig().getInt("database.port",3306) + "/" + getConfig().getString("database.name","realsmp") + "?useSsl=false";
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
                s.executeUpdate("CREATE TABLE IF NOT EXISTS signshop_sign_style_v1 (shop_id BIGINT PRIMARY KEY, dye_color VARCHAR(32) NULL, glowing TINYINT(1) NOT NULL DEFAULT 0)");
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

    private void hookVault() {
        try {
            Class<?> type = Class.forName("net.milkbowl.vault.economy.Economy");
            Object registration = Bukkit.getServicesManager().getRegistration(type);
            if (registration != null) vaultEconomy = registration.getClass().getMethod("getProvider").invoke(registration);
        } catch (Throwable ignored) { vaultEconomy = null; }
    }

    private void loadShops() throws SQLException {
        Map<Long,Boolean> hologramSettings=new HashMap<>();
        Map<Long,String> signColors=new HashMap<>();Map<Long,Boolean> signGlows=new HashMap<>();
        try(PreparedStatement hp=db.prepareStatement("SELECT shop_id,enabled FROM signshop_holograms_v1");ResultSet hr=hp.executeQuery()){while(hr.next())hologramSettings.put(hr.getLong(1),hr.getBoolean(2));}
        try(PreparedStatement sp=db.prepareStatement("SELECT shop_id,dye_color,glowing FROM signshop_sign_style_v1");ResultSet sr=sp.executeQuery()){while(sr.next()){signColors.put(sr.getLong(1),sr.getString(2));signGlows.put(sr.getLong(1),sr.getBoolean(3));}}
        try (PreparedStatement ps=db.prepareStatement("SELECT * FROM signshop_shops_v2"); ResultSet rs=ps.executeQuery()) {
            while(rs.next()) {
                Shop s = new Shop(rs.getLong("id"),rs.getString("shop_key"),rs.getString("sign_key"),rs.getString("world_name"),
                        rs.getInt("sx"),rs.getInt("sy"),rs.getInt("sz"),rs.getInt("cx"),rs.getInt("cy"),rs.getInt("cz"),
                        UUID.fromString(rs.getString("owner_uuid")),rs.getString("owner_name"),decodeItem(rs.getString("item_data")),
                        rs.getInt("amount"),rs.getLong("price"));
                s.hologramEnabled=hologramSettings.getOrDefault(s.id,true);
                s.signDyeColor=signColors.get(s.id);s.signGlowing=signGlows.getOrDefault(s.id,false);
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
            case "price" -> { if(a.length!=2){msg(p,"Usage: /sign_shop price <amount>");break;} updatePrice(p,a[1]); }
            case "amount" -> { if(a.length!=2){msg(p,"Usage: /sign_shop amount <amount>");break;} updateAmount(p,a[1]); }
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

    private void help(Player p) {
        msg(p,"/sign_shop create | info | item | amount <n> | price <n>");
        msg(p,"/sign_shop addmember <player> | removemember <player>");
        msg(p,"/ss hologram <on|off> | /ss reload (admin)");
        msg(p,"/sign_shop addcoowner <player> | removecoowner <player> | transfer <player> | delete");
        msg(p,"/sign_shop admin");
    }
    private void adminHelp(Player p) {
        msg(p,"Admin: /sign_shop admin price <min> <max>");
        msg(p,"Admin: /sign_shop admin cooldown <seconds> | delete <shopId>");
        msg(p,"Admin: /sign_shop admin stats <player> | history <player>");
    }
    private void msg(CommandSender p,String s){p.sendMessage(color(getConfig().getString("messages.prefix","&d[SignShop] &f"))+s);}
    private Shop targeted(Player p) {
        var hit=p.rayTraceBlocks(7);
        if(hit==null||hit.getHitBlock()==null)return null;
        Block b=hit.getHitBlock();
        Shop s=bySign(b);
        if(s==null) for(BlockFace f:BlockFace.values()) { s=bySign(b.getRelative(f)); if(s!=null)break; }
        return s;
    }
    private Block targetSign(Player p) {
        var hit=p.rayTraceBlocks(7);
        return hit==null?null:hit.getHitBlock();
    }
    private void create(Player p) {
        Block signBlock=targetSign(p);
        if(signBlock==null||!(signBlock.getState() instanceof Sign)) {msg(p,"Look directly at a sign attached to a chest or barrel.");return;}
        Block container=null;
        for(BlockFace f:BlockFace.values()) { Block n=signBlock.getRelative(f); if(n.getState() instanceof Container){container=n;break;} }
        if(container==null){msg(p,"The sign must be attached to a chest or barrel.");return;}
        if(!(container.getState() instanceof Chest || container.getType()==Material.BARREL)){msg(p,"Only chests and barrels are supported.");return;}
        if(bySign(signBlock)!=null||byContainer(container)!=null){msg(p,"This sign or container already belongs to a shop.");return;}
        ItemStack held=p.getInventory().getItemInMainHand();
        if(held.getType().isAir()){msg(p,"Hold the item you want to sell, then run this command.");return;}
        int limit=shopLimit(p);
        long owned=shops.values().stream().filter(s->s.owner.equals(p.getUniqueId())).count();
        if(owned>=limit&&!p.hasPermission("signshop.admin")){msg(p,"Your shop limit is "+limit+".");return;}
        try {
            String sk=key(signBlock.getLocation()), ck=key(container.getLocation());
            try(PreparedStatement ps=db.prepareStatement("INSERT INTO signshop_shops_v2(shop_key,sign_key,world_name,sx,sy,sz,cx,cy,cz,owner_uuid,owner_name,item_data,item_type,amount,price) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",Statement.RETURN_GENERATED_KEYS)){
                int i=1; ps.setString(i++,ck);ps.setString(i++,sk);ps.setString(i++,container.getWorld().getName());
                ps.setInt(i++,signBlock.getX());ps.setInt(i++,signBlock.getY());ps.setInt(i++,signBlock.getZ());
                ps.setInt(i++,container.getX());ps.setInt(i++,container.getY());ps.setInt(i++,container.getZ());
                ps.setString(i++,p.getUniqueId().toString());ps.setString(i++,p.getName());ps.setString(i++,encodeItem(held.asOne()));
                ps.setString(i++,held.getType().name());ps.setInt(i++,1);ps.setLong(i,1);ps.executeUpdate();
                try(ResultSet rs=ps.getGeneratedKeys()){rs.next();Shop s=new Shop(rs.getLong(1),ck,sk,container.getWorld().getName(),signBlock.getX(),signBlock.getY(),signBlock.getZ(),container.getX(),container.getY(),container.getZ(),p.getUniqueId(),p.getName(),held.asOne(),1,1);shops.put(sk,s);refreshSign(s);}
            }
            msg(p,"Shop created. Set its price with /sign_shop price <amount> and bundle with /sign_shop amount <n>.");
        }catch(Exception e){msg(p,"Could not create shop: "+e.getMessage());getLogger().warning(e.toString());}
    }
    private int shopLimit(Player p) {
        if(p.hasPermission("signshop.limit.unlimited"))return Integer.MAX_VALUE;
        int n=getConfig().getInt("shops.default-limit",3);
        for(int i=1;i<=1000;i++)if(p.hasPermission("signshop.limit."+i))n=Math.max(n,i);
        return n;
    }
    private void info(Player p) {
        Shop s=targeted(p); if(s==null){msg(p,"Look at one of your shop signs.");return;}
        msg(p,"Shop #"+s.id+" | Owner: "+s.ownerName+" | Item: "+s.item.getType()+" | Bundle: "+s.amount+" | Price: "+s.price+" Diamonds");
        msg(p,"Your role: "+role(s,p.getUniqueId()));
    }
    private String role(Shop s,UUID id) {
        if(s.owner.equals(id))return "OWNER";
        try(PreparedStatement ps=db.prepareStatement("SELECT role_name FROM signshop_roles_v2 WHERE shop_id=? AND player_uuid=?")){ps.setLong(1,s.id);ps.setString(2,id.toString());try(ResultSet rs=ps.executeQuery()){return rs.next()?rs.getString(1):"NONE";}}catch(Exception e){return "NONE";}
    }
    private boolean manager(Player p,Shop s) {
        String r=role(s,p.getUniqueId());
        if(p.hasPermission("signshop.admin")||r.equals("OWNER")||r.equals("COOWNER"))return true;
        msg(p,"Only the shop Owner or Co-Owner can manage it.");return false;
    }
    private void updatePrice(Player p,String raw) {
        Shop s=targeted(p);if(s==null||!manager(p,s))return;
        try{long n=Long.parseLong(raw),min=getConfig().getLong("shops.price.minimum",1),max=getConfig().getLong("shops.price.maximum",1000000);
            if(n<min||n>max){msg(p,"Price must be between "+min+" and "+max+".");return;}s.price=n;saveShop(s);refreshSign(s);msg(p,"Shop price updated.");}
        catch(Exception e){msg(p,"Enter a whole number.");}
    }
    private void updateAmount(Player p,String raw) {
        Shop s=targeted(p);if(s==null||!manager(p,s))return;
        try{int n=Integer.parseInt(raw);if(n<1||n>s.item.getMaxStackSize()){msg(p,"Amount must be between 1 and "+s.item.getMaxStackSize()+".");return;}s.amount=n;saveShop(s);refreshSign(s);msg(p,"Bundle amount updated.");}
        catch(Exception e){msg(p,"Enter a whole number.");}
    }
    private void updateItem(Player p) {
        Shop s=targeted(p);if(s==null||!manager(p,s))return;
        ItemStack held=p.getInventory().getItemInMainHand();if(held.getType().isAir()){msg(p,"Hold the product item.");return;}
        ItemStack previousItem=s.item;int previousAmount=s.amount;
        s.item=held.asOne();s.amount=Math.min(s.amount,s.item.getMaxStackSize());
        try{saveShop(s);}catch(SQLException ex){s.item=previousItem;s.amount=previousAmount;msg(p,"Database error; product was not changed.");getLogger().warning("Could not update shop product: "+ex.getMessage());return;}
        refreshSign(s);msg(p,"Shop product updated.");
    }
    private void saveShop(Shop s)throws SQLException {
        try(PreparedStatement ps=db.prepareStatement("UPDATE signshop_shops_v2 SET item_data=?,item_type=?,amount=?,price=? WHERE id=?")){
            ps.setString(1,encodeItem(s.item));ps.setString(2,s.item.getType().name());ps.setInt(3,s.amount);ps.setLong(4,s.price);ps.setLong(5,s.id);ps.executeUpdate();
        }
    }
    private void roleCommand(Player p,String[] a,String role,boolean add) {
        if(a.length!=2){msg(p,"Usage: /sign_shop "+(add?"add":"remove")+role.toLowerCase()+" <player>");return;}
        Shop s=targeted(p);if(s==null)return;
        if(!p.hasPermission("signshop.admin")&&!s.owner.equals(p.getUniqueId())){msg(p,"Only the Owner can manage the team.");return;}
        OfflinePlayer target=Bukkit.getOfflinePlayer(a[1]);if(target.getUniqueId().equals(s.owner)){msg(p,"Owner cannot be added as a team member.");return;}
        try(PreparedStatement ps=db.prepareStatement(add?
                "INSERT INTO signshop_roles_v2(shop_id,player_uuid,player_name,role_name) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE player_name=VALUES(player_name),role_name=VALUES(role_name)":
                "DELETE FROM signshop_roles_v2 WHERE shop_id=? AND player_uuid=?")){
            ps.setLong(1,s.id);ps.setString(2,target.getUniqueId().toString());
            if(add){ps.setString(3,a[1]);ps.setString(4,role);}ps.executeUpdate();
            msg(p,add?"Added "+a[1]+" as "+role+".":"Removed "+a[1]+" from the team.");
        }catch(Exception e){msg(p,"Database error: "+e.getMessage());}
    }
    private void transfer(Player p,String[] a) {
        if(a.length!=2){msg(p,"Usage: /sign_shop transfer <player>");return;}
        Shop s=targeted(p);if(s==null)return;
        if(!p.hasPermission("signshop.admin")&&!s.owner.equals(p.getUniqueId())){msg(p,"Only the Owner can transfer this shop.");return;}
        OfflinePlayer target=Bukkit.getOfflinePlayer(a[1]);
        try{
            db.setAutoCommit(false);
            try(PreparedStatement del=db.prepareStatement("DELETE FROM signshop_roles_v2 WHERE shop_id=? AND player_uuid=?")){del.setLong(1,s.id);del.setString(2,target.getUniqueId().toString());del.executeUpdate();}
            try(PreparedStatement ins=db.prepareStatement("INSERT INTO signshop_roles_v2(shop_id,player_uuid,player_name,role_name) VALUES(?,?,?,'COOWNER') ON DUPLICATE KEY UPDATE role_name='COOWNER'")){ins.setLong(1,s.id);ins.setString(2,s.owner.toString());ins.setString(3,s.ownerName);ins.executeUpdate();}
            try(PreparedStatement up=db.prepareStatement("UPDATE signshop_shops_v2 SET owner_uuid=?,owner_name=? WHERE id=?")){up.setString(1,target.getUniqueId().toString());up.setString(2,a[1]);up.setLong(3,s.id);up.executeUpdate();}
            db.commit();s.owner=target.getUniqueId();s.ownerName=a[1];refreshSign(s);msg(p,"Shop ownership transferred to "+a[1]+".");
        }catch(Exception e){try{db.rollback();}catch(Exception ignored){}msg(p,"Transfer failed: "+e.getMessage());}
        finally{try{db.setAutoCommit(true);}catch(Exception ignored){}}
    }
    private void delete(Player p) {
        Shop s=targeted(p);if(s==null)return;
        if(!p.hasPermission("signshop.admin")&&!s.owner.equals(p.getUniqueId())){msg(p,"Only the Owner can delete this shop.");return;}
        removeShop(s,true);msg(p,"Shop deleted. Container and its contents were kept.");
    }
    private void removeShop(Shop s,boolean removeSign) {
        removeHologram(s);
        try(PreparedStatement a=db.prepareStatement("DELETE FROM signshop_roles_v2 WHERE shop_id=?");PreparedStatement b=db.prepareStatement("DELETE FROM signshop_shops_v2 WHERE id=?")){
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
    private String color(String value){return ChatColor.translateAlternateColorCodes('&',value==null?"":value);}
    private String itemDisplayName(Shop s){
        ItemMeta meta=s.item.getItemMeta();
        if(meta!=null&&meta.hasDisplayName())return meta.getDisplayName();
        String raw=s.item.getType().name().toLowerCase(Locale.ROOT).replace('_',' ');
        StringBuilder out=new StringBuilder();for(String part:raw.split(" "))out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1)).append(' ');
        return out.toString().trim();
    }
    private NamespacedKey hologramKey(){return new NamespacedKey(this,"shop_id");}
    private void refreshVisuals(Shop s){refreshSign(s);refreshHologram(s);}
    private void refreshSign(Shop s) {
        Location l=loc(s,true);if(l==null||!(l.getBlock().getState() instanceof Sign sign))return;
        String[] lines={color(getConfig().getString(hasStock(s)?"sign.available-text":"sign.unavailable-text",hasStock(s)?"&aAVAILABLE":"&cOUT OF STOCK")),
                color(getConfig().getString("sign.owner-format","&f{owner}").replace("{owner}",s.ownerName)),
                color(getConfig().getString("sign.item-format","&e{item} x{amount}").replace("{item}",s.item.getType().name()).replace("{amount}",String.valueOf(s.amount))),
                color(getConfig().getString("sign.price-color","&b"))+getConfig().getString("sign.price-format","{price} Diamonds").replace("{price}",String.valueOf(s.price)).replace("{amount}",String.valueOf(s.amount))};
        if(s.signDyeColor!=null)for(int i=0;i<lines.length;i++)lines[i]=ChatColor.stripColor(lines[i]);
        boolean changed=false;for(int i=0;i<4;i++)if(!Objects.equals(sign.getLine(i),lines[i])){sign.setLine(i,lines[i]);changed=true;}
        SignSide front=sign.getSide(Side.FRONT);
        DyeColor desiredColor=s.signDyeColor==null?DyeColor.BLACK:DyeColor.valueOf(s.signDyeColor);
        if(front.getColor()!=desiredColor){front.setColor(desiredColor);changed=true;}
        if(front.isGlowingText()!=s.signGlowing){front.setGlowingText(s.signGlowing);changed=true;}
        if(changed)sign.update(true,false);
    }
    private String hologramText(Shop s){
        return color(getConfig().getString("hologram.price-color","&b"))+
                getConfig().getString("hologram.price-format","{price} $ per {amount}")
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
        String[] lines={color(getConfig().getString(stock?"sign.available-text":"sign.unavailable-text",stock?"&aAVAILABLE":"&cOUT OF STOCK")),
                color(getConfig().getString("sign.owner-format","&f{owner}").replace("{owner}",s.ownerName)),
                color(getConfig().getString("sign.item-format","&e{item} x{amount}").replace("{item}",s.item.getType().name()).replace("{amount}",String.valueOf(s.amount))),
                color(getConfig().getString("sign.price-color","&b"))+getConfig().getString("sign.price-format","{price} Diamonds").replace("{price}",String.valueOf(s.price)).replace("{amount}",String.valueOf(s.amount))};
        boolean changed=false;for(int i=0;i<4;i++)if(!Objects.equals(sign.getLine(i),lines[i])){sign.setLine(i,lines[i]);changed=true;}
        if(changed)sign.update(true,false);
    }
    private void refreshHologram(Shop s){
        if(!s.hologramEnabled||!getConfig().getBoolean("hologram.enabled",true)){removeHologram(s);return;}
        Location base=loc(s,false);if(base==null)return;
        World world=base.getWorld();Location itemAt=base.clone().add(0.5,getConfig().getDouble("hologram.item-height",1.15),0.5);
        Location priceAt=base.clone().add(0.5,getConfig().getDouble("hologram.price-height",1.95),0.5);
        ItemDisplay itemDisplay=null;TextDisplay priceDisplay=null;
        for(org.bukkit.entity.Entity entity:hologramEntities(s)){
            if(tagged(entity,s,"item")&&entity instanceof ItemDisplay d){if(itemDisplay==null)itemDisplay=d;else d.remove();}
            if(tagged(entity,s,"price")&&entity instanceof TextDisplay d){if(priceDisplay==null)priceDisplay=d;else d.remove();}
        }
        final NamespacedKey idKey=hologramKey(),typeKey=hologramTypeKey();
        if(itemDisplay==null)itemDisplay=world.spawn(itemAt,ItemDisplay.class,d->{
            d.getPersistentDataContainer().set(idKey,org.bukkit.persistence.PersistentDataType.LONG,s.id);
            d.getPersistentDataContainer().set(typeKey,org.bukkit.persistence.PersistentDataType.STRING,"item");
            d.setItemStack(s.item.clone());d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setBillboard(Display.Billboard.FIXED);d.setRotation((float)getConfig().getDouble("hologram.fixed-yaw",0.0),0f);d.setViewRange((float)getConfig().getDouble("hologram.view-range",1.0));
            d.setPersistent(true);d.setInvulnerable(true);d.setGravity(false);d.setVisibleByDefault(false);
        });
        else {itemDisplay.setItemStack(s.item.clone());itemDisplay.setRotation((float)getConfig().getDouble("hologram.fixed-yaw",0.0),0f);if(itemDisplay.getLocation().distanceSquared(itemAt)>0.01)itemDisplay.teleport(itemAt);}
        if(priceDisplay==null)priceDisplay=world.spawn(priceAt,TextDisplay.class,d->{
            d.getPersistentDataContainer().set(idKey,org.bukkit.persistence.PersistentDataType.LONG,s.id);
            d.getPersistentDataContainer().set(typeKey,org.bukkit.persistence.PersistentDataType.STRING,"price");
            d.setBillboard(Display.Billboard.FIXED);d.setRotation((float)getConfig().getDouble("hologram.fixed-yaw",0.0),0f);d.setAlignment(TextDisplay.TextAlignment.CENTER);
            d.setSeeThrough(false);d.setShadowed(true);d.setDefaultBackground(false);d.setPersistent(true);d.setInvulnerable(true);d.setGravity(false);
            d.setViewRange((float)getConfig().getDouble("hologram.view-range",1.0));d.setVisibleByDefault(false);d.setText(hologramText(s));
        });
        else {if(!priceDisplay.getText().equals(hologramText(s)))priceDisplay.setText(hologramText(s));priceDisplay.setRotation((float)getConfig().getDouble("hologram.fixed-yaw",0.0),0f);if(priceDisplay.getLocation().distanceSquared(priceAt)>0.01)priceDisplay.teleport(priceAt);}
        itemDisplay.setVisibleByDefault(false);priceDisplay.setVisibleByDefault(false);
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
        List<org.bukkit.entity.Entity> entities=hologramEntities(s);if(entities.isEmpty())return;
        Location target=loc(s,false);if(target==null)return;target.add(0.5,getConfig().getDouble("hologram.item-height",1.15),0.5);
        boolean enabled=s.hologramEnabled&&getConfig().getBoolean("hologram.enabled",true);
        for(Player player:Bukkit.getOnlinePlayers()){
            boolean visible=enabled&&player.getWorld().equals(target.getWorld())&&canSeeHologram(player,target);
            for(org.bukkit.entity.Entity entity:entities){if(visible)player.showEntity(this,entity);else player.hideEntity(this,entity);}
        }
    }
    private void removeHologram(Shop s){
        for(org.bukkit.entity.Entity entity:hologramEntities(s))entity.remove();
    }
    private void reloadPluginConfig(Player p){
        if(!p.hasPermission("signshop.admin")){msg(p,"You do not have permission.");return;}
        reloadConfig();cooldownSeconds=getConfig().getLong("shops.cooldown.seconds",0);
        for(Shop shop:shops.values())refreshVisuals(shop);
        msg(p,color(getConfig().getString("messages.reload-success","&aSignShop configuration reloaded.")));
    }
    private void hologramCommand(Player p,String[] a){
        if(a.length!=2||!(a[1].equalsIgnoreCase("on")||a[1].equalsIgnoreCase("off"))){msg(p,"Usage: /ss hologram <on|off>");return;}
        Shop shop=targeted(p);if(shop==null){msg(p,"Look at the sign of the shop you want to change.");return;}
        if(!p.hasPermission("signshop.admin")&&!shop.owner.equals(p.getUniqueId())){msg(p,"Only the shop Owner or an admin can change its hologram.");return;}
        boolean enabled=a[1].equalsIgnoreCase("on");shop.hologramEnabled=enabled;
        try(PreparedStatement ps=db.prepareStatement("INSERT INTO signshop_holograms_v1(shop_id,enabled) VALUES(?,?) ON DUPLICATE KEY UPDATE enabled=VALUES(enabled)")){
            ps.setLong(1,shop.id);ps.setBoolean(2,enabled);ps.executeUpdate();
        }catch(SQLException ex){shop.hologramEnabled=!enabled;msg(p,"Could not save hologram setting.");return;}
        if(enabled)refreshHologram(shop);else removeHologram(shop);
        msg(p,color(getConfig().getString(enabled?"messages.hologram-enabled":"messages.hologram-disabled",enabled?"&aHologram enabled.":"&cHologram disabled.")));
    }

    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void interact(PlayerInteractEvent e) {
        if(e.getAction()!=org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK||e.getClickedBlock()==null)return;
        Player p=e.getPlayer();Block b=e.getClickedBlock();
        Shop signShop=bySign(b);
        if(signShop!=null){
            if(e.getHand()!=org.bukkit.inventory.EquipmentSlot.HAND)return;
            ItemStack held=p.getInventory().getItemInMainHand();
            if(handleSignAppearance(p,signShop,held)) {e.setCancelled(true);return;}
            e.setCancelled(true);purchase(p,signShop);return;
        }
        Shop chestShop=byContainer(b);
        if(chestShop!=null&&!p.hasPermission("signshop.admin")&&role(chestShop,p.getUniqueId()).equals("NONE")){e.setCancelled(true);msg(p,"This shop container is protected.");}
    }
    private boolean handleSignAppearance(Player player,Shop shop,ItemStack held){
        if(!getConfig().getBoolean("sign.customization.enabled",true)||held==null||held.getType().isAir())return false;
        if(!player.hasPermission("signshop.admin")&&!shop.owner.equals(player.getUniqueId()))return false;
        Material type=held.getType();DyeColor dye=null;boolean glowChange=false;boolean glowing=false;
        if(type.name().endsWith("_DYE")){
            try{dye=DyeColor.valueOf(type.name().substring(0,type.name().length()-4));}catch(IllegalArgumentException ignored){return false;}
        }else if(type==Material.GLOW_INK_SAC){glowChange=true;glowing=true;}
        else if(type==Material.INK_SAC){glowChange=true;glowing=false;}
        else return false;
        if(dye!=null&&!getConfig().getBoolean("sign.customization.allow-dye",true))return false;
        if(glowChange&&!getConfig().getBoolean("sign.customization.allow-glow-ink",true))return false;
        String previousColor=shop.signDyeColor;boolean previousGlow=shop.signGlowing;
        if(dye!=null)shop.signDyeColor=dye.name();else shop.signGlowing=glowing;
        try(PreparedStatement ps=db.prepareStatement("INSERT INTO signshop_sign_style_v1(shop_id,dye_color,glowing) VALUES(?,?,?) ON DUPLICATE KEY UPDATE dye_color=VALUES(dye_color),glowing=VALUES(glowing)")){
            ps.setLong(1,shop.id);ps.setString(2,shop.signDyeColor);ps.setBoolean(3,shop.signGlowing);ps.executeUpdate();
        }catch(SQLException ex){
            shop.signDyeColor=previousColor;shop.signGlowing=previousGlow;
            msg(player,"Could not save sign appearance.");getLogger().warning("Could not save sign style: "+ex.getMessage());return true;
        }
        if(!player.getGameMode().equals(GameMode.CREATIVE)){
            held.setAmount(held.getAmount()-1);
            player.getInventory().setItemInMainHand(held.getAmount()<=0?null:held);
        }
        refreshSign(shop);
        String message=dye!=null?"messages.sign-dyed":"messages.sign-glow-changed";
        msg(player,color(getConfig().getString(message,dye!=null?"&aSign color changed.":"&aSign glow updated.")));
        return true;
    }
    private void purchase(Player buyer,Shop s) {
        if(role(s,buyer.getUniqueId()).equals("OWNER")||role(s,buyer.getUniqueId()).equals("COOWNER")||role(s,buyer.getUniqueId()).equals("MEMBER")){msg(buyer,"Your shop team cannot buy from this shop.");return;}
        if(vaultEconomy==null){hookVault();if(vaultEconomy==null){msg(buyer,"Vault economy provider is unavailable.");return;}}
        String cd=String.valueOf(s.id);long now=System.currentTimeMillis();
        if(cooldownSeconds>0&&cooldowns.getOrDefault(cd,0L)>now){msg(buyer,"This shop is on cooldown.");return;}
        Location cl=loc(s,false);if(cl==null||!(cl.getBlock().getState() instanceof Container container)){msg(buyer,"Shop container is unavailable.");return;}
        Inventory inv=container.getInventory();
        int remaining=s.amount;
        for(ItemStack it:inv.getContents())if(it!=null&&it.isSimilar(s.item))remaining-=it.getAmount();
        if(remaining>0){msg(buyer,"Not enough stock for one full bundle.");return;}
        Inventory simulated=Bukkit.createInventory(null,inv.getSize());
        simulated.setContents(cloneContents(inv.getContents()));
        removeItems(simulated,s.item,s.amount);
        ItemStack diamonds=new ItemStack(Material.DIAMOND,(int)Math.min(Integer.MAX_VALUE,s.price));
        if(s.price>Integer.MAX_VALUE){msg(buyer,"Price is too high for physical Diamond payout.");return;}
        Map<Integer,ItemStack> overflow=simulated.addItem(diamonds);
        if(!overflow.isEmpty()){msg(buyer,"Shop chest has no room for the Diamond payment. Purchase cancelled.");return;}
        if(!vaultHas(buyer,s.price)){msg(buyer,"You do not have enough virtual Diamonds.");return;}
        ItemStack[] originalContents=cloneContents(inv.getContents());
        long transactionId;
        try(PreparedStatement ps=db.prepareStatement("INSERT INTO signshop_transactions_v2(shop_id,buyer_uuid,buyer_name,owner_uuid,owner_name,item_type,quantity,price) VALUES(?,?,?,?,?,?,?,?)",Statement.RETURN_GENERATED_KEYS)){
            ps.setLong(1,s.id);ps.setString(2,buyer.getUniqueId().toString());ps.setString(3,buyer.getName());ps.setString(4,s.owner.toString());ps.setString(5,s.ownerName);ps.setString(6,s.item.getType().name());ps.setInt(7,s.amount);ps.setLong(8,s.price);ps.executeUpdate();
            try(ResultSet keys=ps.getGeneratedKeys()){if(!keys.next())throw new SQLException("No transaction id returned");transactionId=keys.getLong(1);}
        }catch(Exception ex){msg(buyer,"Could not record this purchase. Nothing was charged.");getLogger().severe("Transaction logging failed: "+ex.getMessage());return;}
        if(!vaultWithdraw(buyer,s.price)){deleteTransaction(transactionId);msg(buyer,"Payment failed. No items were changed.");return;}
        try {
            inv.setContents(cloneContents(simulated.getContents()));
            Map<Integer,ItemStack> buyerOverflow=buyer.getInventory().addItem(bundle(s.item,s.amount));
            for(ItemStack it:buyerOverflow.values())buyer.getWorld().dropItemNaturally(buyer.getLocation(),it);
            cooldowns.put(cd,now+cooldownSeconds*1000L);
            msg(buyer,"Purchased "+s.amount+"x "+s.item.getType()+" for "+s.price+" virtual Diamonds. Physical Diamonds paid into the shop chest.");
        } catch(Exception ex) {
            inv.setContents(originalContents);
            vaultDeposit(buyer,s.price);
            deleteTransaction(transactionId);
            msg(buyer,"Purchase failed and your virtual Diamonds were refunded. Contact staff if anything looks wrong.");
            getLogger().severe("Purchase mutation failed; attempted rollback: "+ex.getMessage());
        }
    }
    private void deleteTransaction(long id) {
        try(PreparedStatement ps=db.prepareStatement("DELETE FROM signshop_transactions_v2 WHERE id=?")){ps.setLong(1,id);ps.executeUpdate();}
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
        if(!p.hasPermission("signshop.admin")){msg(p,"You do not have permission.");return;}
        if(a.length==0){adminHelp(p);return;}
        try {
            switch(a[0].toLowerCase(Locale.ROOT)){
                case "cooldown"->{if(a.length!=2)break;cooldownSeconds=Math.max(0,Long.parseLong(a[1]));getConfig().set("shops.cooldown.seconds",cooldownSeconds);saveConfig();msg(p,"Shared per-shop cooldown set to "+cooldownSeconds+" seconds.");}
                case "price"->{if(a.length!=3)break;long min=Long.parseLong(a[1]),max=Long.parseLong(a[2]);if(min<1||max<min)break;getConfig().set("shops.price.minimum",min);getConfig().set("shops.price.maximum",max);saveConfig();msg(p,"Global price range updated.");}
                case "delete"->{if(a.length!=2)break;long id=Long.parseLong(a[1]);Shop s=shops.values().stream().filter(x->x.id==id).findFirst().orElse(null);if(s==null){msg(p,"Shop ID not found.");break;}removeShop(s,true);msg(p,"Shop #"+id+" deleted.");}
                case "stats"->stats(p,a,false);
                case "history"->stats(p,a,true);
                default->adminHelp(p);
            }
        }catch(Exception ex){msg(p,"Invalid arguments. Use /sign_shop admin.");}
    }
    private void stats(Player p,String[] a,boolean history)throws Exception {
        if(a.length!=2){msg(p,"Usage: /sign_shop admin "+(history?"history":"stats")+" <player>");return;}
        OfflinePlayer target=Bukkit.getOfflinePlayer(a[1]);
        try(PreparedStatement ps=db.prepareStatement(history?
                "SELECT created_at,item_type,quantity,price,buyer_name FROM signshop_transactions_v2 WHERE owner_uuid=? OR buyer_uuid=? ORDER BY id DESC LIMIT 20":
                "SELECT COUNT(*) c,COALESCE(SUM(price),0) total,COALESCE(SUM(quantity),0) items FROM signshop_transactions_v2 WHERE owner_uuid=?")){
            ps.setString(1,target.getUniqueId().toString());if(history)ps.setString(2,target.getUniqueId().toString());
            try(ResultSet rs=ps.executeQuery()){if(history){msg(p,"Recent transactions for "+a[1]+":");while(rs.next())msg(p,rs.getTimestamp("created_at")+" | "+rs.getString("item_type")+" x"+rs.getInt("quantity")+" | "+rs.getLong("price")+" | "+rs.getString("buyer_name"));}else if(rs.next())msg(p,a[1]+": sales="+rs.getLong("c")+", Diamonds="+rs.getLong("total")+", items="+rs.getLong("items"));}
        }
    }
    private List<String> completions(String[] a) {
        if(a.length==1)return Arrays.asList("create","info","item","amount","price","hologram","reload","addmember","removemember","addcoowner","removecoowner","transfer","delete","admin");
        if(a.length==2&&a[0].equalsIgnoreCase("hologram"))return Arrays.asList("on","off");
        if(a.length==2&&a[0].equalsIgnoreCase("admin"))return Arrays.asList("price","cooldown","stats","history","delete");
        return Collections.emptyList();
    }

    private static final class Shop {
        boolean hologramEnabled=true;
        String signDyeColor=null;boolean signGlowing=false;
        final long id; final String containerKey,signKey,world; final int sx,sy,sz,cx,cy,cz;
        UUID owner; String ownerName; ItemStack item; int amount; long price;
        Shop(long id,String containerKey,String signKey,String world,int sx,int sy,int sz,int cx,int cy,int cz,UUID owner,String ownerName,ItemStack item,int amount,long price){
            this.id=id;this.containerKey=containerKey;this.signKey=signKey;this.world=world;this.sx=sx;this.sy=sy;this.sz=sz;this.cx=cx;this.cy=cy;this.cz=cz;this.owner=owner;this.ownerName=ownerName;this.item=item;this.amount=amount;this.price=price;
        }
    }
}