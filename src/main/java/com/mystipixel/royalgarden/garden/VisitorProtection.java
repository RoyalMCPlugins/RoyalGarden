package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.config.Messages;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;

import java.util.function.Predicate;

/**
 * What someone in a Garden that is not theirs may do with things that are not blocks: nothing. That is also
 * its own player on another profile, for the moment between a profile switch and the teleport away, so items
 * cannot be carried from one profile to another through a Garden. {@link GardenProtection} has the blocks.
 */
public final class VisitorProtection implements Listener {

    private final Messages messages;
    private Predicate<Entity> mayFight = entity -> false;

    public VisitorProtection(Messages messages) {
        this.messages = messages;
    }

    /** Mobs a visitor may hit, such as pests when anyone may kill them. */
    public void setMayFight(Predicate<Entity> mayFight) {
        this.mayFight = mayFight == null ? entity -> false : mayFight;
    }

    private static boolean outsider(Player player, World world) {
        return GardenWorlds.isGarden(world) && !GardenOwners.owns(player, world)
                && !player.hasPermission(GardenProtection.BYPASS);
    }

    private void refuse(Player player, World world, Cancellable event, boolean tell) {
        if (outsider(player, world)) {
            event.setCancelled(true);
            if (tell) {
                messages.actionBar(player, "deny-visitor");
            }
        }
    }

    // Items stay where they are, whatever visitors-can-interact says: that is for doors and buttons.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            refuse(player, event.getItem().getWorld(), event, false);      // fires every tick next to the item
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArrow(PlayerPickupArrowEvent event) {
        refuse(event.getPlayer(), event.getArrow().getWorld(), event, false);
    }

    // Dropped items could be left for a hopper, or for the Garden's owner on another profile.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        refuse(event.getPlayer(), event.getItemDrop().getWorld(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        refuse(event.getPlayer(), event.getRightClicked().getWorld(), event, true);
    }

    // Item frames, animals, villagers, boats and chest minecarts.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent event) {
        if (!(event.getRightClicked() instanceof Player)) {
            refuse(event.getPlayer(), event.getRightClicked().getWorld(), event, true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractAt(PlayerInteractAtEntityEvent event) {
        if (!(event.getRightClicked() instanceof Player)) {
            refuse(event.getPlayer(), event.getRightClicked().getWorld(), event, true);
        }
    }

    // Players are left to the world's own pvp rule.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Player attacker = attacker(event.getDamager());
        if (attacker != null && !(event.getEntity() instanceof Player) && !mayFight.test(event.getEntity())) {
            refuse(attacker, event.getEntity().getWorld(), event, true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleDamage(VehicleDamageEvent event) {
        Player attacker = event.getAttacker() == null ? null : attacker(event.getAttacker());
        if (attacker != null) {
            refuse(attacker, event.getVehicle().getWorld(), event, true);
        }
    }

    private static Player attacker(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        return damager instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter
                ? shooter : null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onShear(PlayerShearEntityEvent event) {
        refuse(event.getPlayer(), event.getEntity().getWorld(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucket(PlayerBucketEntityEvent event) {
        refuse(event.getPlayer(), event.getEntity().getWorld(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLeash(PlayerLeashEntityEvent event) {
        refuse(event.getPlayer(), event.getEntity().getWorld(), event, true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onUnleash(PlayerUnleashEntityEvent event) {
        refuse(event.getPlayer(), event.getEntity().getWorld(), event, true);
    }
}
