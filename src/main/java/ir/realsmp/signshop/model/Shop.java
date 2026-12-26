package ir.realsmp.signshop.model;

import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;
import java.util.UUID;

public record Shop(long id, Location signLocation, Location containerLocation,
                   UUID ownerUuid, String ownerName, ItemStack product,
                   int amountPerPurchase, long price) { }
