package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.composter.ComposterConfig;
import com.mystipixel.royalgarden.composter.ComposterService;
import com.mystipixel.royalgarden.composter.ComposterStore;
import com.mystipixel.royalgarden.composter.TestMoves;
import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalgarden.storage.LocalRecords;
import com.mystipixel.royalgarden.visitor.Offer;
import com.mystipixel.royalgarden.visitor.TestVisitors;
import com.mystipixel.royalgarden.visitor.VisitorConfig;
import com.mystipixel.royalgarden.visitor.VisitorService;
import com.mystipixel.royalgarden.visitor.VisitorStore;
import com.willfp.eco.core.items.Items;
import com.willfp.eco.core.items.TestableItem;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/** Items that go between a Garden and its player, with the server killed at every point in between. */
class ItemMovesTest {

    private static final Logger LOGGER = Logger.getLogger("test");
    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID GARDEN = UUID.randomUUID();
    private static final UUID PROFILE = UUID.randomUUID();

    @TempDir
    Path data;

    private final List<MockedStatic<?>> statics = new ArrayList<>();
    private MockedStatic<GardenOwners> owners;
    private final FakeProfiles profiles = new FakeProfiles(10);
    private final Player player = mock(Player.class);
    private final TestableItem item = mock(TestableItem.class);
    private final Material wheat = mock(Material.class);   // the real one needs a server
    private int copper;
    private YamlWriter writer;
    private ComposterService composter;
    private VisitorService visitors;

    @BeforeEach
    void start() {
        owners = keep(mockStatic(GardenOwners.class));
        owners.when(() -> GardenOwners.of(player)).thenReturn(GARDEN);
        owners.when(() -> GardenOwners.ofOrTell(player)).thenReturn(GARDEN);
        owners.when(() -> GardenOwners.playerOf(GARDEN)).thenReturn(PLAYER);
        owners.when(() -> GardenOwners.profileOf(GARDEN)).thenReturn(PROFILE);
        keep(mockStatic(Bukkit.class));
        MockedStatic<Items> items = keep(mockStatic(Items.class));
        items.when(() -> Items.lookup(anyString())).thenReturn(item);
        MockedStatic<RewardCommands> rewards = keep(mockStatic(RewardCommands.class));
        rewards.when(() -> RewardCommands.run(any(), any(), any(), any(), any())).thenAnswer(call -> {
            if (call.getArgument(2) == RewardCommands.Kind.COPPER) {
                copper++;
            }
            return null;
        });

        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(wheat);
        when(stack.getMaxStackSize()).thenReturn(64);
        when(stack.clone()).thenReturn(stack);
        when(stack.isSimilar(any())).thenReturn(true);
        when(stack.getAmount()).thenAnswer(call -> profiles.items);
        doAnswer(call -> profiles.items = call.getArgument(0)).when(stack).setAmount(anyInt());
        ItemStack given = mock(ItemStack.class);
        when(given.getType()).thenReturn(wheat);
        when(given.getMaxStackSize()).thenReturn(64);
        when(given.clone()).thenReturn(given);
        int[] size = new int[1];
        doAnswer(call -> size[0] = call.getArgument(0)).when(given).setAmount(anyInt());
        when(item.getItem()).thenReturn(given);
        when(item.matches(any())).thenReturn(true);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getStorageContents()).thenAnswer(call -> new ItemStack[]{stack});
        when(inventory.addItem(any(ItemStack[].class))).thenAnswer(call -> {
            profiles.items += size[0];
            return new java.util.HashMap<>();
        });
        when(player.getInventory()).thenReturn(inventory);
        when(player.getUniqueId()).thenReturn(PLAYER);
        when(player.getName()).thenReturn("Alex");
        boot();
    }

    private <T> MockedStatic<T> keep(MockedStatic<T> made) {
        statics.add(made);
        return made;
    }

    @AfterEach
    void stop() {
        statics.forEach(MockedStatic::close);
        writer.close();
    }

    // The server starts, with what is on disk.
    private void boot() {
        writer = new YamlWriter(LOGGER);
        LocalRecords records = new LocalRecords(data.toFile(), LOGGER, writer);
        Messages messages = mock(Messages.class);
        when(messages.raw(anyString(), any(String[].class))).thenReturn("");
        ComposterConfig machine = mock(ComposterConfig.class);
        when(machine.enabled()).thenReturn(true);
        when(machine.outputItem()).thenReturn("wheat");
        when(machine.baseInterval()).thenReturn(600_000L);
        when(machine.barFilled()).thenReturn("");
        when(machine.barEmpty()).thenReturn("");
        when(machine.matterPerCompost()).thenReturn(100.0);
        when(machine.fuelPerCompost()).thenReturn(100.0);
        when(machine.baseMatterCap()).thenReturn(1000.0);
        when(machine.matterSources()).thenReturn(List.of(new ComposterConfig.Source("wheat", item, 2)));
        composter = new ComposterService(machine, new ComposterStore(records, LOGGER), messages, null, LOGGER);
        TestMoves.set(composter, new ItemMoves(profiles));
        VisitorConfig guests = mock(VisitorConfig.class);
        when(guests.copperEnabled()).thenReturn(true);
        when(guests.copperCommand()).thenReturn("pay");
        when(guests.copperCurrency()).thenReturn("copper");
        when(guests.maxQueue(anyInt())).thenReturn(5);
        visitors = new VisitorService(guests, new VisitorStore(records, LOGGER), messages, LOGGER);
        TestVisitors.set(visitors, new ItemMoves(profiles));
    }

    private void crash() {
        writer.close();
        profiles.crash();
        boot();
        composter.settle(player);
        visitors.settle(player);
    }

    private void composter(long stored, double matter) {
        assertEquals(stored, composter.store().get(GARDEN).stored());
        assertEquals(matter, composter.store().get(GARDEN).matter());
    }

    private void fill(long stored) {
        composter.store().get(GARDEN).setStored(stored);
        composter.store().get(GARDEN).setLastTick(System.currentTimeMillis());
        assertTrue(composter.store().save(GARDEN));
    }

    private Offer guest() {
        Offer offer = new Offer("00000001", "bob", List.of(new Offer.Wanted("wheat", 4, "")), 9, 0, 1);
        visitors.store().get(GARDEN).add(offer);
        visitors.store().save(GARDEN);
        return offer;
    }

    private void served(int times) {
        assertEquals(times, visitors.store().get(GARDEN).served());
        assertEquals(times, copper);
        assertEquals(10 - 4 * times, profiles.items);
        assertEquals(1 - times, visitors.store().get(GARDEN).queued());
    }

    @Test
    void compostIsBackInTheComposterIfThePlayerWasNotSaved() {
        fill(3);
        assertTrue(composter.collect(player));
        assertEquals(13, profiles.items);
        crash();
        assertEquals(10, profiles.items);
        composter(3, 0);
        assertEquals(0, composter.store().get(GARDEN).collected());
        assertTrue(composter.collect(player));         // and can be taken again
        profiles.answer(true);
        crash();
        assertEquals(13, profiles.items);
        composter(0, 0);
    }

    @Test
    void compostIsTakenOnceIfThePlayerWasSaved() {
        fill(3);
        composter.collect(player);
        profiles.store();                              // killed before the answer came
        crash();
        assertEquals(13, profiles.items);
        composter(0, 0);
        profiles.answer(true);
        crash();
        composter(0, 0);
        assertEquals(3, composter.store().get(GARDEN).collected());
    }

    @Test
    void whatWasPutInIsInOnePlace() {
        fill(0);
        assertTrue(composter.insert(player, ComposterService.Kind.MATTER, true));
        composter(0, 20);
        crash();
        assertEquals(10, profiles.items);
        composter(0, 0);
    }

    @Test
    void aVisitorIsStillThereIfThePlayerWasNotSaved() {
        assertTrue(visitors.accept(player, guest().id()));
        assertEquals(6, profiles.items);
        assertEquals(0, copper, "nothing is paid before the items are gone for good");
        assertFalse(visitors.accept(player, "00000001"));
        crash();
        served(0);
        assertTrue(visitors.accept(player, "00000001"));
        profiles.answer(true);
        served(1);
        crash();
        served(1);
    }

    @Test
    void aVisitorPaysOnceIfThePlayerWasSavedJustBeforeTheCrash() {
        visitors.accept(player, guest().id());
        profiles.store();
        crash();
        assertEquals(0, copper);
        profiles.answer(true);
        served(1);
        crash();
        served(1);
    }

    @Test
    void aSaveThatFailsIsAskedForAgain() {
        visitors.accept(player, guest().id());
        profiles.answer(false);
        assertEquals(0, copper);
        visitors.settle(player);
        profiles.answer(true);
        served(1);
    }

    @Test
    void someoneWhoLeavesFirstIsPaidWhenTheyAreBack() {
        visitors.accept(player, guest().id());
        owners.when(() -> GardenOwners.of(player)).thenReturn(null);
        visitors.left(GARDEN);
        profiles.answer(true);
        assertEquals(0, copper);
        owners.when(() -> GardenOwners.of(player)).thenReturn(GARDEN);
        visitors.settle(player);
        profiles.answer(true);
        served(1);
    }

    @Test
    void loadingTheGardenAgainDoesNotMakeAMoveFinal() {
        visitors.accept(player, guest().id());
        profiles.answer(false);
        writer.close();
        boot();                                        // the Garden alone, as on a reload
        visitors.settle(player);
        assertEquals(0, copper);
        crash();
        served(0);
    }

    @Test
    void nothingMovesWhileThePlayerIsNotSaved() {
        profiles.loaded = false;
        fill(3);
        assertFalse(composter.collect(player));
        assertFalse(visitors.accept(player, guest().id()));
        composter(3, 0);
        served(0);
    }

    @Test
    void aGardenOnAnotherProfileSinceKeepsWhatItSays() {
        fill(3);
        composter.collect(player);
        profiles.store();
        writer.close();
        boot();
        profiles.setNote(PLAYER, "");                  // the other profile's
        owners.when(() -> GardenOwners.profileOf(GARDEN)).thenReturn(UUID.randomUUID());
        composter.settle(player);
        composter(0, 0);
    }

    @Test
    void withoutNotesEverythingIsPaidAtOnce() {
        profiles.hasNotes = false;
        visitors.accept(player, guest().id());
        served(1);
        fill(3);
        composter.collect(player);
        composter(0, 0);
        assertEquals(9, profiles.items);
    }
}
