package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.command.CommandGarden;
import com.mystipixel.royalgarden.config.GardenConfig;
import com.mystipixel.royalgarden.config.Messages;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Players visiting each other's Gardens: {@code /garden visit <player>} and {@code /garden access}. Off unless
 * {@code visiting.enabled} is on. A visitor can only look: see {@link VisitorProtection} and
 * {@code protection:} in config.yml.
 */
public final class GardenVisits {

    /** Who may visit a Garden besides its friends. {@code COOP}: members of the coop profile it is on. */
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
    private final Executor mainThread;
    // whose friend is being looked up
    private final Set<UUID> looking = new HashSet<>();
    // visitor -> the Garden /garden visit took them to
    private final Map<UUID, UUID> guests = new HashMap<>();

    public GardenVisits(GardenConfig config, Messages messages, GardenWorlds worlds, Supplier<Location> elsewhere,
                        Executor mainThread) {
        this.mainThread = mainThread;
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
        if (worlds.state(garden).friends().containsKey(visitor.getUniqueId())) {
            return true;
        }
        UUID own = GardenOwners.of(visitor);
        UUID profile = own == null ? null : GardenOwners.profileOf(own);
        return access(garden).admits(profile != null && profile.equals(GardenOwners.profileOf(garden)));
    }

    /**
     * {@code /garden access [private|coop|public | add|remove <player> | list]}; with no argument it says who
     * may visit now.
     */
    public void access(Player owner, String typed, String name) {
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
            if (!friends(garden).isEmpty()) {
                listFriends(owner, garden);
            }
            return;
        }
        switch (typed.toLowerCase(Locale.ROOT)) {
            case "add" -> {
                addFriend(owner, garden, name);
                return;
            }
            case "remove" -> {
                removeFriend(owner, garden, name);
                return;
            }
            case "list" -> {
                listFriends(owner, garden);
                return;
            }
            default -> {
            }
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
        recheck(garden);
    }

    /** Names on a Garden's friends list, in the order they were added. */
    public List<String> friends(UUID garden) {
        return List.copyOf(worlds.state(garden).friends().values());
    }

    private void listFriends(Player owner, UUID garden) {
        List<String> names = friends(garden);
        messages.send(owner, names.isEmpty() ? "visiting-friends-none" : "visiting-friends",
                "%count%", String.valueOf(names.size()), "%friends%", String.join(", ", names));
    }

    // Anyone who has played here can be added, online or not.
    private void addFriend(Player owner, UUID garden, String typed) {
        if (editable(owner, garden, typed) == null) {
            return;
        }
        OfflinePlayer known = Bukkit.getOfflinePlayerIfCached(typed);
        if (known != null) {
            addFriend(owner, garden, typed, known);
            return;
        }
        // the server only remembers recent names; asking for an older one blocks, so not on this thread
        if (!looking.add(owner.getUniqueId())) {
            return;
        }
        CompletableFuture.supplyAsync(() -> {
            OfflinePlayer found = Bukkit.getOfflinePlayer(typed);
            return found.hasPlayedBefore() ? found : null;
        }).whenCompleteAsync((found, failure) -> {
            looking.remove(owner.getUniqueId());
            if (!garden.equals(GardenOwners.of(owner))) {
                return;                                // left, or switched to another profile
            }
            if (found == null) {
                messages.send(owner, "visiting-friend-unknown", "%player%", typed);
            } else {
                addFriend(owner, garden, typed, found);
            }
        }, mainThread);
    }

    private void addFriend(Player owner, UUID garden, String typed, OfflinePlayer friend) {
        GardenState state = editable(owner, garden, typed);
        if (state == null) {
            return;
        }
        UUID id = friend.getUniqueId();
        String name = friend.getName() == null ? typed : friend.getName();
        if (id.equals(owner.getUniqueId())) {
            messages.send(owner, "visiting-friend-self");
            return;
        }
        if (state.friends().containsKey(id)) {
            messages.send(owner, "visiting-friend-already", "%player%", name);
            return;
        }
        int most = config.maxFriends();
        if (most > 0 && state.friends().size() >= most) {
            messages.send(owner, "visiting-friends-full", "%max%", String.valueOf(most));
            return;
        }
        state.friends().put(id, name);
        worlds.saveLater(state);
        messages.send(owner, "visiting-friend-added", "%player%", name);
    }

    private void removeFriend(Player owner, UUID garden, String typed) {
        GardenState state = editable(owner, garden, typed);
        if (state == null) {
            return;
        }
        OfflinePlayer known = Bukkit.getOfflinePlayerIfCached(typed);
        UUID id = known != null && state.friends().containsKey(known.getUniqueId()) ? known.getUniqueId() : null;
        if (id == null) {                              // they changed their name since
            for (Map.Entry<UUID, String> friend : state.friends().entrySet()) {
                if (friend.getValue().equalsIgnoreCase(typed)) {
                    id = friend.getKey();
                }
            }
        }
        if (id == null) {
            messages.send(owner, "visiting-friend-not-listed", "%player%", typed);
            return;
        }
        String name = state.friends().remove(id);
        worlds.saveLater(state);
        messages.send(owner, "visiting-friend-removed", "%player%", name);
        recheck(garden);
    }

    // null, having said why, when the list can't be changed
    private GardenState editable(Player owner, UUID garden, String typed) {
        GardenState state = worlds.state(garden);
        if (typed == null || state.readOnly()) {
            messages.send(owner, typed == null ? "visiting-access-usage" : "garden-unreadable");
            return null;
        }
        return state;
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
            guests.put(visitor.getUniqueId(), garden);
            visitor.teleportAsync(GardenBuilder.spawn(world)).thenAccept(moved -> {
                if (!moved) {
                    guests.remove(visitor.getUniqueId(), garden);
                    return;
                }
                if (check(visitor)) {                  // it may have closed on the way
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
        if (most > 0 && world != null && !visitor.getWorld().equals(world) && count(world, garden) >= most) {
            messages.send(visitor, "visiting-full", "%player%", owner.getName());
            return false;
        }
        return true;
    }

    private static int count(World world, UUID garden) {
        int count = 0;
        for (Player player : world.getPlayers()) {
            if (!garden.equals(GardenOwners.of(player))) {
                count++;
            }
        }
        return count;
    }

    /** Looks at everyone in this Garden again: it was closed, or its owner left. */
    public void recheck(UUID garden) {
        World world = Bukkit.getWorld(GardenWorlds.worldName(garden));
        if (world != null) {
            world.getPlayers().forEach(this::check);
        }
    }

    /** After the config was reloaded. */
    public void recheckAll() {
        Bukkit.getOnlinePlayers().forEach(this::check);
    }

    /**
     * Sends a player away from a Garden they may not be in, and returns whether they may stay. Staff may, and
     * while visiting is off so may anyone who did not come with {@code /garden visit}.
     */
    public boolean check(Player guest) {
        UUID garden = GardenWorlds.ownerOf(guest.getWorld());
        boolean came = garden != null && garden.equals(guests.get(guest.getUniqueId()));
        if (!came) {
            guests.remove(guest.getUniqueId());
        }
        if (garden == null || garden.equals(GardenOwners.of(guest))
                // its own player on another profile is already being moved by the switch
                || guest.getUniqueId().equals(GardenOwners.playerOf(garden))
                || guest.hasPermission(GardenProtection.BYPASS) || guest.hasPermission(CommandGarden.ADMIN)
                || !enabled() && !came) {
            return true;
        }
        if (enabled() && GardenOwners.onlineOwner(garden) != null && admits(garden, guest)) {
            return true;
        }
        guests.remove(guest.getUniqueId());
        guest.leaveVehicle();
        guest.teleportAsync(elsewhere.get());
        messages.send(guest, "visiting-closed", "%player%", GardenOwners.nameOf(garden));
        return false;
    }

    public void left(UUID player) {
        guests.remove(player);
    }
}
