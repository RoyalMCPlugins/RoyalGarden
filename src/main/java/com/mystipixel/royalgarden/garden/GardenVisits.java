package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.config.GardenConfig;
import com.mystipixel.royalgarden.config.Messages;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Players visiting each other's Gardens: {@code /garden visit <player>} and {@code /garden access}. Off unless
 * {@code visiting.enabled} is on. A visitor can only look: see {@link VisitorProtection} and
 * {@code protection:} in config.yml.
 */
public final class GardenVisits {

    /** Who may visit a Garden. {@code COOP}: members of the coop profile it is on. */
    public enum Access {
        PRIVATE, COOP, PUBLIC;

        public static Access parse(String raw) {
            for (Access access : values()) {
                if (raw != null && access.name().equalsIgnoreCase(raw.trim())) {
                    return access;
                }
            }
            return null;
        }

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** @param sameProfile whether the visitor is playing the coop profile this Garden is on */
        boolean admits(boolean sameProfile) {
            return this == PUBLIC || this == COOP && sameProfile;
        }
    }

    private final GardenConfig config;
    private final Messages messages;
    private final GardenWorlds worlds;
    private final Supplier<Location> elsewhere;

    public GardenVisits(GardenConfig config, Messages messages, GardenWorlds worlds, Supplier<Location> elsewhere) {
        this.config = config;
        this.messages = messages;
        this.worlds = worlds;
        this.elsewhere = elsewhere;
    }

    public boolean enabled() {
        return config.visitingEnabled();
    }

    public Access access(UUID garden) {
        Access set = Access.parse(worlds.state(garden).access());
        return set != null ? set : config.defaultAccess();
    }

    private String name(Access access) {
        return switch (access) {
            case PRIVATE -> messages.raw("visiting-access-private");
            case COOP -> messages.raw("visiting-access-coop");
            case PUBLIC -> messages.raw("visiting-access-public");
        };
    }

    private boolean admits(UUID garden, Player visitor) {
        UUID own = GardenOwners.of(visitor);
        UUID profile = own == null ? null : GardenOwners.profileOf(own);
        return access(garden).admits(profile != null && profile.equals(GardenOwners.profileOf(garden)));
    }

    /** {@code /garden access [private|coop|public]}; with no argument it says who may visit now. */
    public void access(Player owner, String typed) {
        if (!enabled()) {
            messages.send(owner, "visiting-off");
            return;
        }
        UUID garden = GardenOwners.ofOrTell(owner);
        if (garden == null) {
            return;
        }
        if (typed == null) {
            messages.send(owner, "visiting-access", "%access%", name(access(garden)));
            return;
        }
        Access wanted = Access.parse(typed);
        if (wanted == null) {
            messages.send(owner, "visiting-access-usage");
            return;
        }
        GardenState state = worlds.state(garden);
        if (state.readOnly()) {
            messages.send(owner, "garden-unreadable");
            return;
        }
        state.setAccess(wanted.key());
        worlds.saveLater(state);
        messages.send(owner, "visiting-access-set", "%access%", name(wanted));
        sendAway(garden, false);
    }

    /** {@code /garden visit <player>}: the Garden of the profile that player is on now. */
    public void visit(Player visitor, String name) {
        if (!enabled()) {
            messages.send(visitor, "visiting-off");
            return;
        }
        Player owner = name == null ? null : Bukkit.getPlayerExact(name);
        if (owner == null || !visitor.canSee(owner)) {
            messages.send(visitor, name == null ? "visiting-usage" : "visiting-not-online", "%player%",
                    String.valueOf(name));
            return;
        }
        UUID garden = GardenOwners.of(owner);
        if (garden == null || !worlds.hasGarden(garden)) {
            messages.send(visitor, "visiting-no-garden", "%player%", owner.getName());
            return;
        }
        if (garden.equals(GardenOwners.of(visitor))) {
            messages.send(visitor, "visiting-own");
            return;
        }
        if (!allowed(visitor, owner, garden)) {
            return;
        }
        worlds.open(garden).whenComplete((world, error) -> {
            if (error != null || world == null || !worlds.isLoaded(garden)) {
                messages.send(visitor, "garden-open-failed");
                return;
            }
            // either of them may have left or switched, or it may have been closed, while it opened
            if (!visitor.isOnline() || !garden.equals(GardenOwners.of(owner)) || !allowed(visitor, owner, garden)) {
                return;
            }
            visitor.teleportAsync(GardenBuilder.spawn(world)).thenAccept(moved -> {
                if (moved) {
                    messages.send(visitor, "visiting-welcome", "%player%", owner.getName());
                    messages.send(owner, "visiting-arrived", "%player%", visitor.getName());
                }
            });
        });
    }

    private boolean allowed(Player visitor, Player owner, UUID garden) {
        if (!admits(garden, visitor)) {
            messages.send(visitor, "visiting-refused", "%player%", owner.getName());
            return false;
        }
        int most = config.maxVisitors();
        World world = Bukkit.getWorld(GardenWorlds.worldName(garden));
        if (most > 0 && world != null && !visitor.getWorld().equals(world) && guests(world, garden) >= most) {
            messages.send(visitor, "visiting-full", "%player%", owner.getName());
            return false;
        }
        return true;
    }

    private static int guests(World world, UUID garden) {
        int count = 0;
        for (Player player : world.getPlayers()) {
            if (!garden.equals(GardenOwners.of(player))) {
                count++;
            }
        }
        return count;
    }

    /**
     * Sends visitors who may no longer be there away; all of them if {@code everyone}. Staff stay, and so do
     * players who came some other way while visiting is off.
     */
    public void sendAway(UUID garden, boolean everyone) {
        World world = enabled() ? Bukkit.getWorld(GardenWorlds.worldName(garden)) : null;
        if (world == null) {
            return;
        }
        UUID player = GardenOwners.playerOf(garden);
        for (Player guest : world.getPlayers()) {
            // its own player is already being moved by the profile switch
            if (guest.getUniqueId().equals(player) || garden.equals(GardenOwners.of(guest))
                    || guest.hasPermission(GardenProtection.BYPASS) || !everyone && admits(garden, guest)) {
                continue;
            }
            guest.leaveVehicle();
            guest.teleportAsync(elsewhere.get());
            messages.send(guest, "visiting-closed", "%player%", GardenOwners.nameOf(garden));
        }
    }
}
