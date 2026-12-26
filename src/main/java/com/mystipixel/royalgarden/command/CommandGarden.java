package com.mystipixel.royalgarden.command;

import com.mystipixel.royalgarden.garden.GardenVisits;
import com.mystipixel.royalgarden.composter.ComposterMenu;
import com.mystipixel.royalgarden.composter.ComposterService;
import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalgarden.garden.ClearingService;
import com.mystipixel.royalgarden.garden.Farmhouse;
import com.mystipixel.royalgarden.garden.GardenBuilder;
import com.mystipixel.royalgarden.garden.GardenLayout;
import com.mystipixel.royalgarden.garden.GardenHolds;
import com.mystipixel.royalgarden.garden.GardenOwners;
import com.mystipixel.royalgarden.garden.RewardCommands;
import com.mystipixel.royalgarden.garden.SharedGardens;
import com.mystipixel.royalgarden.storage.DatabaseRecords;
import com.mystipixel.royalgarden.garden.GardenState;
import com.mystipixel.royalgarden.garden.GardenWorlds;
import com.mystipixel.royalgarden.garden.PresetLibrary;
import com.mystipixel.royalgarden.level.GardenLevels;
import com.mystipixel.royalgarden.milestone.MilestoneCrop;
import com.mystipixel.royalgarden.milestone.MilestoneMenu;
import com.mystipixel.royalgarden.milestone.MilestoneService;
import com.mystipixel.royalgarden.pest.PestMenu;
import com.mystipixel.royalgarden.pest.PestService;
import com.mystipixel.royalgarden.pest.PestStore;
import com.mystipixel.royalgarden.pest.PestType;
import com.mystipixel.royalgarden.upgrade.UpgradeMenu;
import com.mystipixel.royalgarden.upgrade.UpgradeService;
import com.mystipixel.royalgarden.visitor.Offer;
import com.mystipixel.royalgarden.visitor.VisitorMenu;
import com.mystipixel.royalgarden.visitor.VisitorService;
import com.mystipixel.royalgarden.visitor.VisitorType;
import com.willfp.eco.core.EcoPlugin;
import com.willfp.eco.core.command.impl.PluginCommand;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * {@code /garden}: go to your Garden, building it on first visit. With arguments and {@code
 * royalgarden.admin} it is also the admin tool. Registered through eco's command framework because an
 * extension has no {@code plugin.yml}. The name comes from {@code commands.garden}.
 */
public final class CommandGarden extends PluginCommand {

    /**
     * Not blank: Bukkit resolves an unregistered permission (which {@code ""} is) as OP-only, and eco does
     * not special-case it. Registered with {@code default: true} on enable.
     */
    public static final String PERMISSION = "royalgarden.garden";

    /** Lets a player run the admin subcommands. */
    public static final String ADMIN = "royalgarden.admin";

    private static final List<String> VERBS = List.of("capture", "apply", "flat", "bedrock", "default",
            "delete", "presets", "reload", "reset", "unlock", "lock", "clear", "farmhouse", "visit", "info",
            "profiles", "move", "storage", "milestones", "milestone", "xp", "level", "visitors", "visitor", "upgrades", "upgrade", "composter", "pests");

    private final GardenWorlds worlds;
    private final GardenOwners owners;
    private final Messages messages;
    // reloads every file; returns the ones that could not be read (kept as they were)
    private final Supplier<java.util.List<String>> reload;
    private final Supplier<Location> evacuateTo;
    private MilestoneService milestones;
    private MilestoneMenu milestoneMenu;
    private GardenLevels levels;
    private VisitorService visitors;
    private VisitorMenu visitorMenu;
    private UpgradeService upgrades;
    private UpgradeMenu upgradeMenu;
    private ComposterService composter;
    private ComposterMenu composterMenu;
    private PestService pests;
    private PestMenu pestMenu;
    private ClearingService clearing;
    private GardenVisits visits;
    // storage.type: mysql; null for files
    private SharedGardens shared;
    // players who never were on this server, by name in lower case; see lookingUp
    private final Map<String, UUID> elsewhere = new HashMap<>();

    // They act on one player's Garden, which this server may have to fetch first. move and profiles see to it themselves.
    private static final java.util.Set<String> ON_A_GARDEN = java.util.Set.of("reset", "unlock", "lock", "clear", "visit",
            "info", "milestones", "milestone", "xp", "level", "visitor", "upgrade", "composter", "pests");

    public CommandGarden(EcoPlugin plugin, String name, GardenWorlds worlds, GardenOwners owners,
                         Messages messages,
                         Supplier<java.util.List<String>> reload, Supplier<Location> evacuateTo) {
        // Not players-only: the console needs the admin tools, since other plugins run rewards through it.
        super(plugin, name, PERMISSION, false);
        this.worlds = worlds;
        this.owners = owners;
        this.messages = messages;
        this.reload = reload;
        this.evacuateTo = evacuateTo;
    }

    public void setMilestones(MilestoneService service, MilestoneMenu menu) {
        this.milestones = service;
        this.milestoneMenu = menu;
    }

    public void setLevels(GardenLevels levels) {
        this.levels = levels;
    }

    public void setVisitors(VisitorService service, VisitorMenu menu) {
        this.visitors = service;
        this.visitorMenu = menu;
    }

    public void setUpgrades(UpgradeService service, UpgradeMenu menu) {
        this.upgrades = service;
        this.upgradeMenu = menu;
    }

    public void setComposter(ComposterService service, ComposterMenu menu) {
        this.composter = service;
        this.composterMenu = menu;
    }

    public void setVisits(GardenVisits visits) {
        this.visits = visits;
    }

    public void setShared(SharedGardens shared) {
        this.shared = shared;
    }

    public void setClearing(ClearingService clearing) {
        this.clearing = clearing;
    }

    public void setPests(PestService service, PestMenu menu) {
        this.pests = service;
        this.pestMenu = menu;
    }

    // The console gets only the admin tools that need no player standing anywhere, the ones other plugins
    // call in reward commands.
    @Override
    public void onExecute(CommandSender sender, List<String> args) {
        if (!(sender instanceof Player)) {
            RewardCommands.duringCommand(() -> console(sender, args));
        }
    }

    private void console(CommandSender sender, List<String> args) {
        String verb = args.isEmpty() ? "" : args.get(0).toLowerCase(Locale.ROOT);
        String arg = args.size() > 1 ? args.get(1) : null;
        if (fetching(sender, verb, arg, () -> console(sender, args))) {
            return;
        }
        switch (verb) {
            case "storage" -> storage(sender, arg);
            case "xp" -> xp(sender, args);
            case "level" -> showLevel(sender, arg);
            case "milestone" -> setMilestone(sender, args);
            case "visitor" -> visitor(sender, args);
            case "upgrade" -> upgrade(sender, args);
            case "composter" -> composter(sender, args);
            case "pests" -> pests(sender, args);
            case "reset" -> reset(sender, arg, args.size() > 2 && args.get(2).equalsIgnoreCase("world"));
            case "unlock", "lock" -> setLock(sender, verb.equals("unlock"), arg, args.size() > 2 ? args.get(2) : null);
            case "clear" -> clear(sender, arg, args.size() > 2 ? args.get(2) : null);
            case "info" -> info(sender, arg);
            case "profiles" -> profiles(sender, arg);
            case "move" -> move(sender, args);
            case "reload" -> {
                java.util.List<String> kept = reload.get();
                if (kept.isEmpty()) {
                    messages.send(sender, "admin-reloaded");
                } else {
                    messages.send(sender, "admin-reload-kept", "%files%", String.join(", ", kept));
                }
            }
            default -> messages.send(sender, "console-help");
        }
    }

    @Override
    public void onExecute(Player player, List<String> args) {
        RewardCommands.duringCommand(() -> run(player, args));
    }

    private void run(Player player, List<String> args) {
        if (args.isEmpty()) {
            visit(player);
            return;
        }
        // Everyone may see their own Garden level; with a name it is an admin lookup.
        if (args.get(0).equalsIgnoreCase("level") && (args.size() == 1 || !player.hasPermission(ADMIN))) {
            showLevel(player, null);
            return;
        }
        // Every player can see their own milestones; with a name it is an admin lookup.
        if (args.get(0).equalsIgnoreCase("milestones") && milestoneMenu != null
                && (args.size() == 1 || !player.hasPermission(ADMIN))) {
            UUID own = GardenOwners.ofOrTell(player);
            if (own != null) {
                milestoneMenu.open(player, own, player.getName());
            }
            return;
        }
        if (args.get(0).equalsIgnoreCase("upgrades") && upgradeMenu != null) {
            upgradeMenu.open(player);
            return;
        }
        // Their own Composter; with a name it is the admin tool.
        if (args.get(0).equalsIgnoreCase("composter") && composterMenu != null
                && (args.size() == 1 || !player.hasPermission(ADMIN))) {
            composterMenu.open(player);
            return;
        }
        // Their own pests (and the Pest Log); with a name it is the admin tool.
        if (args.get(0).equalsIgnoreCase("pests") && pestMenu != null && (args.size() == 1
                || (args.size() == 2 && args.get(1).equalsIgnoreCase("log")) || !player.hasPermission(ADMIN))) {
            if (args.size() > 1 && args.get(1).equalsIgnoreCase("log")) {
                pestMenu.openLog(player);
            } else {
                pestMenu.open(player);
            }
            return;
        }
        // Staff visit anyone; everyone else those who allow it.
        if (args.get(0).equalsIgnoreCase("visit") && visits != null && !player.hasPermission(ADMIN)) {
            visits.visit(player, args.size() > 1 ? args.get(1) : null);
            return;
        }
        if (args.get(0).equalsIgnoreCase("access") && visits != null) {
            visits.access(player, args.size() > 1 ? args.get(1) : null, args.size() > 2 ? args.get(2) : null);
            return;
        }
        if (args.get(0).equalsIgnoreCase("visitors") && visitorMenu != null) {
            if (args.size() > 1 && args.get(1).equalsIgnoreCase("log")) {
                visitorMenu.openLog(player, 1);
            } else {
                visitorMenu.open(player);
            }
            return;
        }
        admin(player, args);
    }

    @Override
    public List<String> tabComplete(Player player, List<String> args) {
        if (args.size() > 1 && args.get(0).equalsIgnoreCase("access")) {
            return visits != null && visits.enabled() ? completeAccess(player, args) : List.of();
        }
        if (!player.hasPermission(ADMIN)) {
            if (args.size() == 2 && (args.get(0).equalsIgnoreCase("visitors") || args.get(0).equalsIgnoreCase("pests"))) {
                return "log".startsWith(args.get(1).toLowerCase(Locale.ROOT)) ? List.of("log") : List.of();
            }
            boolean visiting = visits != null && visits.enabled();
            if (visiting && args.size() == 2 && args.get(0).equalsIgnoreCase("visit")) {
                return starting(othersOnline(player), args.get(1));
            }
            if (args.size() > 1) {
                return List.of();
            }
            String typed = args.isEmpty() ? "" : args.get(0).toLowerCase(Locale.ROOT);
            List<String> own = new ArrayList<>(List.of("milestones", "level", "visitors", "upgrades", "composter", "pests"));
            if (visiting) {
                own.addAll(List.of("visit", "access"));
            }
            own.removeIf(option -> !option.startsWith(typed));
            return own;
        }
        List<String> options = new ArrayList<>();
        if (args.size() <= 1) {
            options.addAll(VERBS);
        } else {
            String verb = args.get(0).toLowerCase(Locale.ROOT);
            if (args.size() == 2) {
                switch (verb) {
                    case "farmhouse" -> options.addAll(List.of("set", "unset"));
                    case "storage" -> options.addAll(List.of("import", "export"));
                    case "apply", "default", "delete" -> {
                        options.addAll(worlds.presets().ids());
                        if (verb.equals("apply")) {
                            options.add("flat");
                            options.add("bedrock");
                        }
                    }
                    case "reset", "unlock", "lock", "clear", "visit", "info", "profiles", "move", "milestones", "milestone",
                         "xp", "level",
                         "visitor", "upgrade", "composter", "pests" -> {
                        for (Player online : Bukkit.getOnlinePlayers()) {
                            options.add(online.getName());
                        }
                    }
                    default -> {
                    }
                }
            } else if (verb.equals("move") && (args.size() == 3 || args.size() == 4)) {
                Player owner = Bukkit.getPlayerExact(args.get(1));
                if (owner != null) {
                    for (GardenOwners.Held held : GardenOwners.heldBy(owner.getUniqueId())) {
                        options.add(held.name() != null ? held.name().replace(' ', '_') : held.shortId());
                    }
                }
            } else if (verb.equals("move") && args.size() == 5) {
                options.add("confirm");
            } else if (args.size() == 4 && verb.equals("visitor") && args.get(2).equalsIgnoreCase("add")
                    && visitors != null) {
                for (VisitorType type : visitors.config().visitors()) {
                    options.add(type.id());
                }
            } else if (args.size() == 4 && verb.equals("pests") && args.get(2).equalsIgnoreCase("spawn")
                    && pests != null) {
                for (PestType type : pests.config().pests()) {
                    options.add(type.id());
                }
            } else if (args.size() == 5 && verb.equals("pests") && args.get(2).equalsIgnoreCase("spawn")) {
                for (int pz = 0; pz < GardenLayout.grid(); pz++) {
                    for (int px = 0; px < GardenLayout.grid(); px++) {
                        options.add(GardenLayout.plotName(px, pz));
                    }
                }
            } else if (args.size() == 3) {
                if (verb.equals("unlock") || verb.equals("lock") || verb.equals("clear")) {
                    for (int pz = 0; pz < GardenLayout.grid(); pz++) {
                        for (int px = 0; px < GardenLayout.grid(); px++) {
                            options.add(GardenLayout.plotName(px, pz));
                        }
                    }
                } else if (verb.equals("reset")) {
                    options.add("world");
                } else if (verb.equals("farmhouse")) {
                    options.addAll(Farmhouse.SPOTS);
                } else if (verb.equals("xp")) {
                    options.addAll(List.of("give", "take", "set"));
                } else if (verb.equals("visitor")) {
                    options.addAll(List.of("add", "clear", "stats", "reset-stats"));
                } else if (verb.equals("composter")) {
                    options.addAll(List.of("give-matter", "give-fuel", "collect", "reset"));
                } else if (verb.equals("pests")) {
                    options.addAll(List.of("spawn", "clear", "stats", "reset-stats"));
                } else if (verb.equals("upgrade") && upgrades != null) {
                    for (MilestoneCrop crop : upgrades.crops()) {
                        options.add(crop.id());
                    }
                    options.add("reset");
                } else if (verb.equals("milestone") && milestones != null) {
                    for (MilestoneCrop crop : milestones.config().crops()) {
                        options.add(crop.id());
                    }
                    options.add("reset");
                }
            }
        }
        String typed = args.isEmpty() ? "" : args.get(args.size() - 1).toLowerCase(Locale.ROOT);
        options.removeIf(option -> !option.toLowerCase(Locale.ROOT).startsWith(typed));
        return options;
    }

    // Arguments on /garden rather than their own commands, so one node gates all of them.
    private void admin(Player player, List<String> args) {
        if (!player.hasPermission(ADMIN)) {
            messages.send(player, "no-permission");
            return;
        }
        String verb = args.get(0).toLowerCase(Locale.ROOT);
        String arg = args.size() > 1 ? args.get(1) : null;
        PresetLibrary presets = worlds.presets();
        if (fetching(player, verb, arg, () -> admin(player, args))) {
            return;
        }

        switch (verb) {
            case "storage" -> storage(player, arg);
            case "capture" -> inGarden(player, world -> capture(player, world, lower(arg)));
            case "apply" -> {
                if (arg == null) {
                    // Deliberately not "flat": a bare /garden apply must never flatten the plot you stand on.
                    messages.send(player, "admin-apply-usage");
                    return;
                }
                inGarden(player, world -> apply(player, world, lower(arg)));
            }
            case "flat" -> inGarden(player, world -> apply(player, world, "flat"));
            case "bedrock" -> inGarden(player, world -> apply(player, world, "bedrock"));
            case "default" -> {
                String id = lower(arg);
                if (id != null && !presets.exists(id)) {
                    messages.send(player, "admin-no-preset", "%preset%", id);
                    return;
                }
                presets.setDefault(id);
                messages.send(player, id == null ? "admin-default-cleared" : "admin-default-set", "%preset%", id);
            }
            case "delete" -> messages.send(player, presets.delete(lower(arg)) ? "admin-deleted" : "admin-no-preset",
                    "%preset%", arg);
            case "presets" -> list(player, presets);
            case "reload" -> {
                java.util.List<String> kept = reload.get();
                if (kept.isEmpty()) {
                    messages.send(player, "admin-reloaded");
                } else {
                    messages.send(player, "admin-reload-kept", "%files%", String.join(", ", kept));
                }
            }
            case "reset" -> reset(player, arg, args.size() > 2 && args.get(2).equalsIgnoreCase("world"));
            case "unlock", "lock" -> setLock(player, verb.equals("unlock"), arg, args.size() > 2 ? args.get(2) : null);
            case "clear" -> clear(player, arg, args.size() > 2 ? args.get(2) : null);
            case "farmhouse" -> farmhouse(player, args);
            case "visit" -> adminVisit(player, arg);
            case "info" -> info(player, arg);
            case "profiles" -> profiles(player, arg);
            case "move" -> move(player, args);
            case "milestones" -> viewMilestones(player, arg);
            case "milestone" -> setMilestone(player, args);
            case "xp" -> xp(player, args);
            case "level" -> showLevel(player, arg);
            case "visitor" -> visitor(player, args);
            case "upgrade" -> upgrade(player, args);
            case "composter" -> composter(player, args);
            case "pests" -> pests(player, args);
            default -> messages.send(player, "admin-help");
        }
    }

    // Whether the command has to wait for the Garden it is about; it is run again once that is here, or the sender is
    // told why it can't be had.
    private boolean fetching(CommandSender sender, String verb, String typed, Runnable again) {
        boolean onGarden = ON_A_GARDEN.contains(verb);
        if (shared == null || typed == null || !onGarden && !verb.equals("profiles") && !verb.equals("move")) {
            return false;
        }
        if (!owners.isOpen()) {
            messages.send(sender, "admin-garden-unavailable", "%player%", typed);
            return true;
        }
        if (lookingUp(sender, typed.split(":", 2)[0], again)) {
            return true;
        }
        if (!onGarden) {
            return false;
        }
        Target target = target(sender, typed);
        if (target == null) {
            return true;
        }
        if (shared.records().ready(target.garden())) {
            return false;
        }
        shared.holds().take(target.garden()).whenComplete((claim, error) -> {
            if (claim instanceof DatabaseRecords.Claim.Ours && shared.records().ready(target.garden())) {
                RewardCommands.duringCommand(again);
            } else if (claim instanceof DatabaseRecords.Claim.Elsewhere elsewhere) {
                messages.send(sender, "admin-garden-elsewhere", "%player%", target.name(), "%server%",
                        elsewhere.server());
            } else {
                if (error != null) {
                    getPlugin().getLogger().warning("The Garden of " + target.name() + " could not be read: "
                            + error.getMessage());
                }
                messages.send(sender, "admin-garden-unavailable", "%player%", target.name());
            }
        });
        return true;
    }

    // Someone who only ever played on the other servers is not known by name here, so their id is asked for first.
    private boolean lookingUp(CommandSender sender, String name, Runnable again) {
        if (known(name) != null) {
            return false;
        }
        CompletableFuture<UUID> found = CompletableFuture.supplyAsync(() -> Bukkit.getPlayerUniqueId(name));
        shared.holds().onMain(found).whenComplete((id, error) -> {
            if (id == null || GardenOwners.allOf(id).isEmpty()) {
                messages.send(sender, "admin-unknown-player", "%player%", name);
                return;
            }
            elsewhere.put(name.toLowerCase(Locale.ROOT), id);
            RewardCommands.duringCommand(again);
        });
        return true;
    }

    // /garden storage [import|export]
    private void storage(CommandSender sender, String action) {
        if (shared == null) {
            messages.send(sender, "admin-storage-local");
            return;
        }
        if (action == null) {
            messages.send(sender, "admin-storage-status", "%database%", shared.settings().database().where(),
                    "%server%", shared.settings().server(), "%held%", String.valueOf(shared.records().held().size()));
            messages.send(sender, "admin-storage-usage");
            return;
        }
        switch (action.toLowerCase(Locale.ROOT)) {
            case "import" -> {
                messages.send(sender, "admin-storage-working");
                shared.importFiles().whenComplete((done, error) -> {
                    if (error != null) {
                        messages.send(sender, "admin-storage-failed", "%error%", String.valueOf(error.getMessage()));
                    } else {
                        messages.send(sender, "admin-storage-imported", "%count%", String.valueOf(done.added()),
                                "%skipped%", String.valueOf(done.skipped().size()));
                    }
                });
            }
            case "export" -> {
                messages.send(sender, "admin-storage-working");
                shared.export().whenComplete((count, error) -> {
                    if (error != null) {
                        messages.send(sender, "admin-storage-failed", "%error%", String.valueOf(error.getMessage()));
                    } else {
                        messages.send(sender, "admin-storage-exported", "%count%", String.valueOf(count));
                    }
                });
            }
            default -> messages.send(sender, "admin-storage-usage");
        }
    }

    private List<String> completeAccess(Player player, List<String> args) {
        List<String> options = new ArrayList<>();
        if (args.size() == 2) {
            for (GardenVisits.Access access : GardenVisits.Access.values()) {
                options.add(access.key());
            }
            options.addAll(List.of("add", "remove", "list"));
        } else if (args.size() == 3) {
            UUID garden = GardenOwners.of(player);
            List<String> friends = garden == null ? List.of() : visits.friends(garden);
            if (args.get(1).equalsIgnoreCase("remove")) {
                options.addAll(friends);
            } else if (args.get(1).equalsIgnoreCase("add")) {
                options.addAll(othersOnline(player));
                options.removeAll(friends);
            }
        }
        return starting(options, args.get(args.size() - 1));
    }

    private static List<String> othersOnline(Player player) {
        List<String> names = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online != player && player.canSee(online)) {
                names.add(online.getName());
            }
        }
        return names;
    }

    private static List<String> starting(List<String> options, String typed) {
        String start = typed.toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.toLowerCase(Locale.ROOT).startsWith(start)).toList();
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private void inGarden(Player player, java.util.function.Consumer<World> action) {
        World world = player.getWorld();
        if (!GardenWorlds.isGarden(world)) {
            messages.send(player, "admin-stand-in-garden");
            return;
        }
        action.accept(world);
    }

    private void list(Player player, PresetLibrary presets) {
        List<String> ids = presets.ids();
        if (ids.isEmpty()) {
            messages.send(player, "admin-presets-empty");
            return;
        }
        messages.send(player, "admin-presets-header");
        for (String id : ids) {
            PresetLibrary.Entry entry = presets.entry(id);
            String flags = (id.equals(presets.defaultId()) ? messages.raw("admin-presets-default") : "")
                    + (entry != null && entry.selectable() ? messages.raw("admin-presets-selectable") : "");
            messages.send(player, "admin-presets-line", "%preset%", id, "%flags%", flags);
        }
    }

    private void capture(Player player, World world, String name) {
        if (name == null || !PresetLibrary.validId(name)) {
            messages.send(player, "admin-capture-usage");
            return;
        }
        int px = GardenLayout.plotAt(player.getLocation().getBlockX());
        int pz = GardenLayout.plotAt(player.getLocation().getBlockZ());
        if (!GardenLayout.inGrid(px, pz)) {
            messages.send(player, "admin-stand-on-plot");
            return;
        }
        if (GardenLayout.isCentre(px, pz)) {
            // The farmhouse plot is never stamped, so capturing it could only ever be a mistake.
            messages.send(player, "admin-capture-farmhouse");
            return;
        }
        if (worlds.isBuilding(world, px, pz)) {
            messages.send(player, "plot-busy", "%plot%", GardenLayout.plotName(px, pz));
            return;
        }
        try {
            int layers = worlds.capture(world, px, pz, name).height();
            messages.send(player, "admin-captured", "%plot%", GardenLayout.plotName(px, pz),
                    "%preset%", name, "%layers%", String.valueOf(layers));
        } catch (IOException failed) {
            messages.send(player, "admin-capture-failed", "%error%", failed.getMessage());
            getPlugin().getLogger().severe("Preset capture failed: " + failed);
        }
    }

    private void apply(Player player, World world, String name) {
        int px = GardenLayout.plotAt(player.getLocation().getBlockX());
        int pz = GardenLayout.plotAt(player.getLocation().getBlockZ());
        String plot = GardenLayout.plotName(px, pz);
        if (!GardenLayout.inGrid(px, pz)) {
            messages.send(player, "admin-stand-on-plot");
            return;
        }
        if (GardenLayout.isCentre(px, pz)) {
            messages.send(player, "admin-apply-farmhouse");
            return;
        }
        if (!worlds.presets().applicable(name)) {
            messages.send(player, "admin-no-preset", "%preset%", name);
            return;
        }
        if (!worlds.rebuild(world, px, pz, name, true)) {
            messages.send(player, "plot-busy", "%plot%", plot);
            return;
        }
        messages.send(player, "admin-applying", "%preset%", name, "%plot%", plot);
    }

    /**
     * The Garden an admin command is about.
     *
     * @param garden its id
     * @param player whose it is
     * @param name   the player's name
     */
    private record Target(UUID garden, UUID player, String name) {

        /** Its player, if online and on that Garden's profile. */
        Player online() {
            return GardenOwners.onlineOwner(garden);
        }
    }

    // <player> is the Garden of the profile they are on (or were last on); <player>:<profile> another one of
    // theirs. Null (with a message) if there is none.
    private Target target(CommandSender sender, String typed) {
        if (typed == null) {
            messages.send(sender, "admin-help");
            return null;
        }
        int colon = typed.indexOf(':');
        OfflinePlayer found = player(sender, colon < 0 ? typed : typed.substring(0, colon));
        if (found == null) {
            return null;
        }
        String name = found.getName() == null ? typed : found.getName();
        if (colon >= 0) {
            GardenOwners.Held held = held(sender, found.getUniqueId(), name, typed.substring(colon + 1));
            if (held != null && held.garden() == null) {
                messages.send(sender, "admin-no-garden", "%player%", name);
                return null;
            }
            return held == null ? null : new Target(held.garden(), found.getUniqueId(), name);
        }
        UUID garden = GardenOwners.forAdmin(found.getUniqueId());
        if (garden == null) {
            messages.send(sender, found.isOnline() ? "garden-loading" : "admin-no-garden", "%player%", name);
            return null;
        }
        return new Target(garden, found.getUniqueId(), name);
    }

    // Null (with a message) if nobody of that name is known here.
    private OfflinePlayer player(CommandSender sender, String name) {
        OfflinePlayer found = known(name);
        if (found == null) {
            messages.send(sender, "admin-unknown-player", "%player%", name);
        }
        return found;
    }

    private OfflinePlayer known(String name) {
        OfflinePlayer found = Bukkit.getPlayerExact(name);
        if (found == null) {
            found = Bukkit.getOfflinePlayerIfCached(name);
        }
        UUID id = found == null ? elsewhere.get(name.toLowerCase(Locale.ROOT)) : null;
        return id == null ? found : Bukkit.getOfflinePlayer(id);
    }

    // One of a player's profiles, by name or the start of its id. Null (with a message) if none fits.
    private GardenOwners.Held held(CommandSender sender, UUID player, String name, String which) {
        GardenOwners.Held held = GardenOwners.find(player, which);
        if (held == null && GardenOwners.listing(player)) {
            messages.send(sender, "admin-profiles-loading", "%player%", name);
        } else if (held == null) {
            messages.send(sender, "admin-no-profile", "%player%", name, "%profile%", which);
        }
        return held;
    }

    // /garden profiles <player>: which Garden is on which of their profiles.
    private void profiles(CommandSender sender, String name) {
        OfflinePlayer found = name == null ? null : player(sender, name);
        if (name == null) {
            messages.send(sender, "admin-help");
        }
        if (found == null) {
            return;
        }
        String who = found.getName() == null ? name : found.getName();
        if (GardenOwners.listing(found.getUniqueId())) {
            messages.send(sender, "admin-profiles-loading", "%player%", who);
            return;
        }
        List<GardenOwners.Held> all = GardenOwners.heldBy(found.getUniqueId());
        if (all.isEmpty()) {
            messages.send(sender, "admin-no-garden", "%player%", who);
            return;
        }
        boolean unread = false;                        // asks for every one of them
        for (GardenOwners.Held held : all) {
            unread |= shared != null && held.garden() != null && !shared.records().known(held.garden());
        }
        if (unread) {
            messages.send(sender, "admin-profiles-loading", "%player%", who);
            return;
        }
        messages.send(sender, "admin-profiles-header", "%player%", who);
        for (GardenOwners.Held held : all) {
            boolean built = held.garden() != null && worlds.hasGarden(held.garden());
            GardenState state = built ? worlds.state(held.garden()) : null;
            messages.send(sender, built ? "admin-profiles-line" : "admin-profiles-line-empty",
                    "%profile%", held.name() != null ? held.name() : held.shortId(),
                    "%profile_id%", held.shortId(),
                    "%gamemode%", held.gamemode() == null ? "?" : held.gamemode(),
                    "%current%", held.current() ? messages.raw("admin-profiles-current") : "",
                    "%unlocked%", state == null ? "0" : String.valueOf(state.unlockedCount()),
                    "%level%", state == null || levels == null ? "-" : String.valueOf(levels.levelOf(state)));
            if (state != null && GardenOwners.onlineOwner(held.garden()) == null) {
                worlds.forget(held.garden());            // looked up for this command only
            }
        }
    }

    // /garden move <player> <from> <to>: gives a Garden to another of the player's profiles, trading places with
    // the one that is there.
    private void move(CommandSender sender, List<String> args) {
        if (args.size() < 4) {
            messages.send(sender, "admin-move-usage");
            return;
        }
        OfflinePlayer found = player(sender, args.get(1));
        if (found == null) {
            return;
        }
        String who = found.getName() == null ? args.get(1) : found.getName();
        GardenOwners.Held from = held(sender, found.getUniqueId(), who, args.get(2));
        GardenOwners.Held to = from == null ? null : held(sender, found.getUniqueId(), who, args.get(3));
        if (to == null) {
            return;
        }
        if (from.garden() == null) {
            messages.send(sender, "admin-move-failed", "%player%", who);
            return;
        }
        // Ironman takes nothing from other profiles; when they trade places the other one gets a Garden too
        for (GardenOwners.Held into : to.garden() == null ? List.of(to) : List.of(to, from)) {
            boolean ironman = "ironman".equalsIgnoreCase(into.gamemode());
            if ((ironman || into.gamemode() == null) && (args.size() < 5 || !args.get(4).equalsIgnoreCase("confirm"))) {
                messages.send(sender, ironman ? "admin-move-ironman" : "admin-move-unknown", "%player%", who,
                        "%profile%", into.name() != null ? into.name() : into.shortId());
                return;
            }
        }
        owners.move(from.garden(), found.getUniqueId(), to.profile()).whenComplete((moved, error) -> {
            String server = GardenHolds.ElsewhereException.in(error);
            if (server != null) {
                messages.send(sender, "admin-garden-elsewhere", "%player%", who, "%server%", server);
            } else if (error != null) {
                getPlugin().getLogger().log(Level.WARNING, "Moving a Garden of " + who + " failed", error);
                messages.send(sender, "admin-garden-unavailable", "%player%", who);
            } else if (!moved) {
                messages.send(sender, "admin-move-failed", "%player%", who);
            } else {
                messages.send(sender, "admin-moved", "%player%", who,
                        "%from%", from.name() != null ? from.name() : from.shortId(),
                        "%to%", to.name() != null ? to.name() : to.shortId());
            }
        });
    }

    private void reset(CommandSender sender, String name, boolean wipeWorld) {
        Target target = target(sender, name);
        if (target == null) {
            return;
        }
        String who = target.name();
        if (visitors != null) {
            visitors.clear(target.garden());       // a reset Garden has nobody waiting at it
        }
        if (pests != null) {
            pests.clear(target.garden());
            if (target.online() == null) {
                pests.store().unload(target.garden());
            }
        }
        worlds.reset(target.garden(), wipeWorld, evacuateTo.get()).whenComplete((ignored, error) -> {
            if (error != null) {
                getPlugin().getLogger().log(Level.WARNING, "Resetting the Garden of " + who + " failed", error);
                messages.send(sender, "admin-reset-failed", "%player%", who, "%error%", String.valueOf(error.getMessage()));
                return;
            }
            messages.send(sender, wipeWorld ? "admin-reset-world" : "admin-reset", "%player%", who);
        });
    }

    private void setLock(CommandSender sender, boolean unlock, String name, String plotName) {
        Target target = target(sender, name);
        if (target == null) {
            return;
        }
        int[] plot = GardenLayout.parsePlot(plotName);
        if (plot == null) {
            messages.send(sender, "admin-bad-plot", "%plot%", String.valueOf(plotName));
            return;
        }
        GardenState state = worlds.state(target.garden());
        if (state.readOnly()) {
            messages.send(sender, "garden-unreadable");
            return;
        }
        boolean changed = unlock ? state.forceUnlock(plot[0], plot[1]) : state.lock(plot[0], plot[1]);
        if (changed && unlock) {
            state.beginClearing(plot[0], plot[1]);     // bought or granted, an overgrown plot needs clearing
        }
        if (changed) {
            worlds.save(state);
        }
        String who = target.name();
        messages.send(sender, changed ? (unlock ? "admin-unlocked" : "admin-locked") : "admin-unchanged",
                "%player%", who, "%plot%", GardenLayout.plotName(plot[0], plot[1]));
    }

    // /garden farmhouse set|unset <spot>, or no arguments to list. A spot is taken from where the admin
    // stands and faces; the Composter's from the block they are looking at.
    private void farmhouse(Player player, List<String> args) {
        String action = args.size() > 1 ? args.get(1).toLowerCase(Locale.ROOT) : "";
        String spot = args.size() > 2 ? args.get(2).toLowerCase(Locale.ROOT) : "";
        if (action.isEmpty()) {
            Farmhouse farmhouse = Farmhouse.current();
            List<String> lines = new ArrayList<>();
            for (String name : Farmhouse.SPOTS) {
                Farmhouse.Anchor at = farmhouse.anchor(name);
                String source = Farmhouse.setSpots().containsKey(name) ? "set" : at != null ? "sign" : "default";
                lines.add(name + " (" + source + (at == null ? "" : String.format(Locale.ROOT, " %.1f %.1f %.1f",
                        at.x(), at.y(), at.z())) + ")");
            }
            messages.send(player, "admin-farmhouse-info", "%farmhouse%",
                    farmhouse.isSchematic() ? farmhouse.file() : "built-in barn", "%spots%", String.join(", ", lines));
            return;
        }
        if (!(action.equals("set") || action.equals("unset")) || !Farmhouse.SPOTS.contains(spot)) {
            messages.send(player, "admin-farmhouse-usage");
            return;
        }
        if (!GardenWorlds.isGarden(player.getWorld())) {
            messages.send(player, "admin-stand-in-garden");
            return;
        }
        Farmhouse.Anchor anchor = null;
        if (action.equals("set")) {
            if (spot.equals("composter")) {
                org.bukkit.block.Block target = player.getTargetBlockExact(6);
                if (target == null) {
                    messages.send(player, "admin-farmhouse-look");
                    return;
                }
                anchor = new Farmhouse.Anchor(target.getX() + 0.5, target.getY(), target.getZ() + 0.5, 0f);
            } else {
                Location at = player.getLocation();
                float yaw = Math.round(at.getYaw() / 45f) * 45f;     // squared up, so a line runs straight
                anchor = new Farmhouse.Anchor(at.getBlockX() + 0.5, at.getBlockY(), at.getBlockZ() + 0.5, yaw);
            }
        }
        try {
            Farmhouse.setSpot(spot, anchor);
        } catch (java.io.IOException failed) {
            getPlugin().getLogger().log(Level.WARNING, "Could not save farmhouse-spots.yml", failed);
            messages.send(player, "admin-farmhouse-failed");
            return;
        }
        worlds.refreshSpots();
        messages.send(player, anchor == null ? "admin-farmhouse-unset" : "admin-farmhouse-set", "%spot%", spot);
    }

    // Marks a plot cleared, whatever debris is left on it.
    private void clear(CommandSender sender, String name, String plotName) {
        Target target = target(sender, name);
        if (target == null) {
            return;
        }
        int[] plot = GardenLayout.parsePlot(plotName);
        if (plot == null) {
            messages.send(sender, "admin-bad-plot", "%plot%", String.valueOf(plotName));
            return;
        }
        GardenState state = worlds.state(target.garden());
        if (state.readOnly()) {
            messages.send(sender, "garden-unreadable");
            return;
        }
        String who = target.name();
        String plotLabel = GardenLayout.plotName(plot[0], plot[1]);
        if (clearing == null || !state.isClearing(plot[0], plot[1])) {
            messages.send(sender, "admin-not-clearing", "%player%", who, "%plot%", plotLabel);
            return;
        }
        clearing.finish(state, plot[0], plot[1], target.online());
        messages.send(sender, "admin-cleared", "%player%", who, "%plot%", plotLabel);
    }

    private void adminVisit(Player sender, String name) {
        Target target = target(sender, name);
        if (target == null) {
            return;
        }
        UUID owner = target.garden();
        if (!worlds.hasGarden(owner)) {
            messages.send(sender, "admin-no-garden", "%player%", target.name());
            return;
        }
        worlds.open(owner).whenComplete((world, error) -> {
            if (error != null || world == null || !worlds.isLoaded(owner)) {
                messages.send(sender, "garden-open-failed");
                return;
            }
            sender.teleportAsync(GardenBuilder.spawn(world));
        });
    }

    private void info(CommandSender sender, String name) {
        Target target = target(sender, name);
        if (target == null) {
            return;
        }
        GardenState state = worlds.state(target.garden());
        List<String> plots = new ArrayList<>();
        for (int[] plot : state.plots()) {
            plots.add(GardenLayout.plotName(plot[0], plot[1]));
        }
        messages.send(sender, "admin-info", "%player%", target.name(),
                "%unlocked%", String.valueOf(state.unlockedCount()),
                "%total%", String.valueOf(GardenLayout.plotCount()),
                "%plots%", String.join(", ", plots),
                "%loaded%", String.valueOf(worlds.isLoaded(target.garden())),
                "%readonly%", String.valueOf(state.readOnly()),
                "%level%", levels == null ? "-" : String.valueOf(levels.level(target.garden())),
                "%xp%", String.valueOf(state.xp()));
    }

    private void showLevel(CommandSender sender, String name) {
        if (levels == null) {
            return;
        }
        UUID owner;
        String who;
        if (name == null) {
            if (!(sender instanceof Player player)) {
                messages.send(sender, "console-help");
                return;
            }
            owner = GardenOwners.ofOrTell(player);
            if (owner == null) {
                return;
            }
            who = player.getName();
        } else {
            Target target = target(sender, name);
            if (target == null) {
                return;
            }
            owner = target.garden();
            who = target.name();
        }
        String[] placeholders = levels.placeholders(owner);
        String[] all = new String[placeholders.length + 2];
        System.arraycopy(placeholders, 0, all, 0, placeholders.length);
        all[placeholders.length] = "%player%";
        all[placeholders.length + 1] = who;
        messages.send(sender, "level-info", all);
    }

    // /garden xp <player> <give|take|set> <amount> [silent]. give pays levels like earned XP (how other
    // plugins award Garden XP); take and set are corrections and pay nothing.
    private void xp(CommandSender sender, List<String> args) {
        if (levels == null || args.size() < 4) {
            messages.send(sender, "admin-xp-usage");
            return;
        }
        Target target = target(sender, args.get(1));
        if (target == null) {
            return;
        }
        long amount;
        try {
            amount = Long.parseLong(args.get(3).replace(",", "").replace("_", ""));
        } catch (NumberFormatException notANumber) {
            messages.send(sender, "admin-xp-usage");
            return;
        }
        UUID owner = target.garden();
        boolean silent = args.size() > 4 && args.get(4).equalsIgnoreCase("silent");
        switch (args.get(2).toLowerCase(Locale.ROOT)) {
            case "give" -> levels.give(owner, amount, silent ? null : "level-source-command");
            case "take" -> levels.set(owner, levels.xp(owner) - amount);
            case "set" -> levels.set(owner, amount);
            default -> {
                messages.send(sender, "admin-xp-usage");
                return;
            }
        }
        String who = target.name();
        String[] placeholders = levels.placeholders(owner);
        String[] all = new String[placeholders.length + 2];
        System.arraycopy(placeholders, 0, all, 0, placeholders.length);
        all[placeholders.length] = "%player%";
        all[placeholders.length + 1] = who;
        messages.send(sender, "admin-xp-done", all);
    }

    // /garden visitor <player> add [visitor] | clear | stats | reset-stats. add ignores the clock, queue
    // limit and level requirements.
    private void visitor(CommandSender sender, List<String> args) {
        if (visitors == null || args.size() < 3) {
            messages.send(sender, "admin-visitor-usage");
            return;
        }
        Target target = target(sender, args.get(1));
        if (target == null) {
            return;
        }
        UUID owner = target.garden();
        String who = target.name();
        switch (args.get(2).toLowerCase(Locale.ROOT)) {
            case "add" -> {
                Offer offer = visitors.summon(owner, args.size() > 3 ? args.get(3) : null);
                if (offer == null) {
                    messages.send(sender, "admin-visitor-none");
                } else {
                    messages.send(sender, "admin-visitor-added", withPlayer(visitors.placeholders(owner, offer), who));
                }
            }
            case "clear" -> {
                visitors.clear(owner);
                messages.send(sender, "admin-visitor-cleared", "%player%", who);
            }
            case "stats" -> messages.send(sender, "admin-visitor-stats",
                    withPlayer(visitors.statPlaceholders(owner), who));
            case "reset-stats" -> {
                if (!visitors.store().readOnly(owner)) {
                    visitors.store().get(owner).resetStats();
                    visitors.store().save(owner);
                }
                messages.send(sender, "admin-visitor-reset", "%player%", who);
            }
            default -> messages.send(sender, "admin-visitor-usage");
        }
        if (target.online() == null) {
            visitors.store().unload(owner);              // looked up for this command only
        }
    }

    // /garden upgrade <player> <crop> <level>, or <player> reset. Corrections: nothing is charged or paid.
    private void upgrade(CommandSender sender, List<String> args) {
        if (upgrades == null || args.size() < 3) {
            messages.send(sender, "admin-upgrade-usage");
            return;
        }
        Target target = target(sender, args.get(1));
        if (target == null) {
            return;
        }
        UUID owner = target.garden();
        String who = target.name();
        if (args.get(2).equalsIgnoreCase("reset")) {
            for (MilestoneCrop crop : upgrades.crops()) {
                upgrades.set(owner, crop, 0);
            }
            messages.send(sender, "admin-upgrade-reset", "%player%", who);
        } else {
            MilestoneCrop crop = upgrades.crop(args.get(2));
            int level;
            try {
                level = Integer.parseInt(args.size() > 3 ? args.get(3) : "");
            } catch (NumberFormatException notANumber) {
                level = -1;
            }
            if (crop == null || level < 0) {
                messages.send(sender, "admin-upgrade-usage");
                return;
            }
            if (!upgrades.set(owner, crop, level)) {
                messages.send(sender, "upgrade-unreadable");
                return;
            }
            messages.send(sender, "admin-upgrade-set", withPlayer(upgrades.placeholders(owner, crop), who));
        }
        if (target.online() == null) {
            upgrades.store().unload(owner);              // looked up for this command only
        }
    }

    // /garden composter <player> give-matter|give-fuel <amount> | collect | reset. collect needs the player
    // online. Nothing is charged.
    private void composter(CommandSender sender, List<String> args) {
        if (composter == null || args.size() < 3) {
            messages.send(sender, "admin-composter-usage");
            return;
        }
        Target target = target(sender, args.get(1));
        if (target == null) {
            return;
        }
        UUID owner = target.garden();
        String who = target.name();
        String action = args.get(2).toLowerCase(Locale.ROOT);
        switch (action) {
            case "give-matter", "give-fuel" -> {
                double amount;
                try {
                    amount = Double.parseDouble(args.size() > 3 ? args.get(3).replace(",", "").replace("_", "") : "");
                } catch (NumberFormatException notANumber) {
                    messages.send(sender, "admin-composter-usage");
                    return;
                }
                ComposterService.Kind kind = action.equals("give-matter")
                        ? ComposterService.Kind.MATTER : ComposterService.Kind.FUEL;
                double added = composter.give(owner, kind, amount);
                if (added < 0) {
                    messages.send(sender, "composter-unreadable");
                } else {
                    messages.send(sender, "admin-composter-given", withPlayer(composter.placeholders(owner), who));
                }
            }
            case "collect" -> {
                Player online = target.online();
                if (online == null) {
                    messages.send(sender, "admin-composter-offline", "%player%", who);
                    return;
                }
                if (composter.collect(online)) {
                    messages.send(sender, "admin-composter-collected", "%player%", who);
                }
            }
            case "reset" -> {
                composter.reset(owner);
                messages.send(sender, "admin-composter-reset", "%player%", who);
            }
            default -> messages.send(sender, "admin-composter-usage");
        }
        if (target.online() == null) {
            composter.store().unload(owner);             // looked up for this command only
        }
    }

    // /garden pests <player> spawn [pest] [plot] | clear | stats | reset-stats. spawn ignores cooldown and
    // chance but not the caps, and needs the Garden loaded. Nothing pays.
    private void pests(CommandSender sender, List<String> args) {
        if (pests == null || args.size() < 3) {
            messages.send(sender, "admin-pests-usage");
            return;
        }
        Target target = target(sender, args.get(1));
        if (target == null) {
            return;
        }
        UUID owner = target.garden();
        String who = target.name();
        switch (args.get(2).toLowerCase(Locale.ROOT)) {
            case "spawn" -> {
                PestType type = null;
                if (args.size() > 3 && !args.get(3).equalsIgnoreCase("random")) {
                    type = pests.config().pest(args.get(3));
                    if (type == null) {
                        messages.send(sender, "admin-pests-no-such-pest", "%pest%", args.get(3));
                        return;
                    }
                }
                int plot = -1;
                if (args.size() > 4) {
                    int[] parsed = GardenLayout.parsePlot(args.get(4));
                    if (parsed == null) {
                        messages.send(sender, "admin-bad-plot", "%plot%", args.get(4));
                        return;
                    }
                    plot = PestStore.pack(parsed[0], parsed[1]);
                }
                World world = Bukkit.getWorld(GardenWorlds.worldName(owner));
                String where = plot < 0 ? "" : PestStore.plotName(plot);
                java.util.function.Consumer<PestService.Outcome> tell = outcome -> messages.send(sender,
                        "admin-pests-spawn-" + outcome.name().toLowerCase(Locale.ROOT).replace('_', '-'),
                        "%player%", who, "%plot%", where);
                if (world == null) {
                    tell.accept(PestService.Outcome.NOT_LOADED);
                } else {
                    pests.spawnNextTick(world, type, plot, null, tell);
                }
            }
            case "clear" -> {
                int removed = pests.clear(owner);
                messages.send(sender, removed < 0 ? "pests-unreadable" : "admin-pests-cleared",
                        "%player%", who, "%amount%", String.valueOf(Math.max(0, removed)));
            }
            case "stats" -> messages.send(sender, "admin-pests-stats", withPlayer(pests.statPlaceholders(owner), who));
            case "reset-stats" -> {
                if (!pests.store().readOnly(owner)) {
                    pests.store().get(owner).resetStats();
                    pests.store().save(owner);
                }
                messages.send(sender, "admin-pests-reset", "%player%", who);
            }
            default -> messages.send(sender, "admin-pests-usage");
        }
        if (target.online() == null) {
            pests.store().unload(owner);                 // looked up for this command only
        }
    }

    private static String[] withPlayer(String[] placeholders, String who) {
        String[] all = new String[placeholders.length + 2];
        System.arraycopy(placeholders, 0, all, 0, placeholders.length);
        all[placeholders.length] = "%player%";
        all[placeholders.length + 1] = who;
        return all;
    }

    private void viewMilestones(Player sender, String name) {
        if (milestoneMenu == null) {
            return;
        }
        Target target = target(sender, name);
        if (target != null) {
            milestoneMenu.open(sender, target.garden(), target.name());
        }
    }

    // /garden milestone <player> <crop> <amount>, or <player> reset. Corrections: no rewards are paid.
    private void setMilestone(CommandSender sender, List<String> args) {
        if (milestones == null || args.size() < 3) {
            messages.send(sender, "admin-milestone-usage");
            return;
        }
        Target target = target(sender, args.get(1));
        if (target == null) {
            return;
        }
        String who = target.name();
        if (args.get(2).equalsIgnoreCase("reset")) {
            milestones.store().reset(target.garden());
            milestones.store().save(target.garden());
            messages.send(sender, "admin-milestone-reset", "%player%", who);
            return;
        }
        MilestoneCrop crop = milestones.config().crop(args.get(2));
        if (crop == null || args.size() < 4) {
            messages.send(sender, "admin-milestone-usage");
            return;
        }
        long amount;
        try {
            amount = Long.parseLong(args.get(3).replace(",", "").replace("_", ""));
        } catch (NumberFormatException notANumber) {
            messages.send(sender, "admin-milestone-usage");
            return;
        }
        milestones.correct(target.garden(), crop, amount);
        messages.send(sender, "admin-milestone-set", "%player%", who, "%crop_name%", crop.displayName(),
                "%total%", String.format("%,d", Math.max(0, amount)),
                "%tier%", String.valueOf(crop.tierOf(Math.max(0, amount))));
    }

    /** To their own Garden; as soon as it is known and here, if it isn't yet. */
    public void visit(Player player) {
        UUID garden = GardenOwners.ofOrTell(player);
        if (garden == null) {
            owners.openOnArrival(player);
            return;
        }
        if (!worlds.isLoaded(garden)) {
            messages.send(player, "garden-opening");
        }
        worlds.open(garden).whenComplete((world, error) -> {
            if (error != null) {
                // The future can fail on either thread; log the whole chain, not just the message.
                getPlugin().getLogger().log(Level.SEVERE, "Failed to open Garden for " + player.getName(), error);
                messages.send(player, "garden-open-failed");
                return;
            }
            if (!garden.equals(GardenOwners.of(player)) || !worlds.isLoaded(garden)) {
                return;                                // left, or switched to another profile, while it opened
            }
            // open() completes on the main thread with the world prepared (Sam included), so the player can be
            // moved straight in.
            player.teleportAsync(GardenBuilder.spawn(world)).thenAccept(moved -> {
                if (moved) {
                    messages.send(player, "garden-welcome");
                }
            });
        });
    }
}
