package com.spacecraft.grid.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Source de composants « convoyeurs » des outils de vaisseau (P9_DESIGN §7.1, étape L3.1) : prélèvement (tampon d'abord,
 * puis une unité tirée du réseau), place (réseau puis tampon, réservations du tick comprises, refus exact quand tout est
 * plein), reste gardé au tampon puis rangé quand la place revient, collecteur du contenu d'un conteneur, et simulation de
 * poussée identique à la poussée réelle.
 */
class ConveyorComponentSourceTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		try {
			new ItemStack(Items.STONE);
		} catch (NullPointerException notBound) {
			// Les composants des objets (taille de pile…) ne sont liés qu'au chargement des registres d'un monde ; une seule fois
			// par JVM (un autre test peut l'avoir déjà fait).
			BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createLookup())
				.forEach(DataComponentInitializers.PendingComponents::apply);
		}
	}

	/** Cargo de test : un conteneur dont le réseau peut tout prendre et où il peut tout déposer. */
	private static final class Cargo implements ConveyorEndpoint {
		final SimpleContainer inventory;

		Cargo(int slots) {
			inventory = new SimpleContainer(slots);
		}

		@Override
		public Container conveyorInventory() {
			return inventory;
		}

		@Override
		public boolean canConveyorExtract(int slot) {
			return true;
		}

		@Override
		public boolean canConveyorInsert(int slot, ItemStack stack) {
			return true;
		}
	}

	/** Machine de test : n'accepte en dépôt que le fer, dans son seul emplacement. */
	private static final class IronOnly implements ConveyorEndpoint {
		final SimpleContainer inventory = new SimpleContainer(1);

		@Override
		public Container conveyorInventory() {
			return inventory;
		}

		@Override
		public boolean canConveyorExtract(int slot) {
			return false;
		}

		@Override
		public boolean canConveyorInsert(int slot, ItemStack stack) {
			return stack.is(Items.IRON_INGOT);
		}
	}

	private static int count(Container container, Item item) {
		int total = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			if (container.getItem(slot).is(item)) {
				total += container.getItem(slot).getCount();
			}
		}
		return total;
	}

	private static final List<ItemStack> LOST = new ArrayList<>();

	private static ConveyorComponentSource source(Container buffer, ConveyorNetwork network) {
		return new ConveyorComponentSource(buffer, network, LOST::add);
	}

	@Test
	void takesFromBufferFirstThenPullsOneUnit() {
		Cargo cargo = new Cargo(3);
		cargo.inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 3));
		SimpleContainer buffer = new SimpleContainer(9);
		buffer.setItem(4, new ItemStack(Items.IRON_INGOT, 1));
		ConveyorComponentSource source = source(buffer, new ConveyorNetwork(List.of(cargo)));

		assertTrue(source.tryTake(Items.IRON_INGOT), "unité du tampon");
		assertEquals(0, count(buffer, Items.IRON_INGOT));
		assertEquals(3, count(cargo.inventory, Items.IRON_INGOT), "le réseau n'est pas touché tant que le tampon en a");
		assertTrue(source.tryTake(Items.IRON_INGOT), "unité tirée du réseau");
		assertEquals(2, count(cargo.inventory, Items.IRON_INGOT), "une seule unité tirée");
		assertTrue(buffer.isEmpty(), "l'unité tirée est consommée, rien ne reste au tampon");
		assertFalse(source.tryTake(Items.GOLD_INGOT), "objet absent du réseau");
		assertEquals(2, count(cargo.inventory, Items.IRON_INGOT), "un refus ne retire rien");
	}

	@Test
	void withoutNetworkOnlyTheBufferServes() {
		SimpleContainer buffer = new SimpleContainer(9);
		ConveyorComponentSource source = new ConveyorComponentSource(buffer, null, LOST::add);
		assertFalse(source.tryTake(Items.IRON_INGOT));
		buffer.setItem(0, new ItemStack(Items.IRON_INGOT, 1));
		assertTrue(source.tryTake(Items.IRON_INGOT));
		for (int i = 0; i < 9 * 64; i++) {
			assertTrue(source.canAccept(Items.STONE), "tampon : place " + i);
			source.reserve(Items.STONE);
		}
		assertFalse(source.canAccept(Items.STONE), "tampon plein");
		source.commit();
		assertEquals(9 * 64, count(buffer, Items.STONE));
	}

	/**
	 * Cargo d'une case avec 62 pierres : deux unités vont au réseau, puis 9 × 64 au tampon ; la suivante est refusée
	 * (outil arrêté). Après le rangement, le tampon se vide dans le réseau quand de la place revient.
	 */
	@Test
	void acceptsUntilNetworkAndBufferAreFullThenKeepsTheRest() {
		LOST.clear();
		Cargo cargo = new Cargo(1);
		cargo.inventory.setItem(0, new ItemStack(Items.STONE, 62));
		SimpleContainer buffer = new SimpleContainer(9);
		ConveyorNetwork network = new ConveyorNetwork(List.of(cargo));
		ConveyorComponentSource source = source(buffer, network);
		int accepted = 0;
		while (source.canAccept(Items.STONE) && accepted < 10_000) {
			source.reserve(Items.STONE);
			accepted++;
		}
		assertEquals(2 + 9 * 64, accepted, "place : 2 au réseau, 576 au tampon");
		assertFalse(source.canAccept(Items.COBBLESTONE), "aucune place pour un autre objet non plus");
		source.commit();
		assertEquals(64, count(cargo.inventory, Items.STONE), "réseau rempli d'abord");
		assertEquals(9 * 64, count(buffer, Items.STONE), "reste au tampon");
		assertTrue(LOST.isEmpty(), "rien par le filet de sécurité");

		// Place revenue dans le cargo : le tampon s'y vide autant que possible.
		cargo.inventory.setItem(0, ItemStack.EMPTY);
		assertFalse(source.flush(), "le tampon ne tient pas en entier dans une case");
		assertEquals(64, count(cargo.inventory, Items.STONE));
		assertEquals(8 * 64, count(buffer, Items.STONE));
	}

	/** Collecteur du contenu d'un conteneur meulé : réseau puis tampon, et ce qui n'entre nulle part est rendu à l'appelant. */
	@Test
	void sinkFillsNetworkThenBufferAndReturnsTheRest() {
		Cargo cargo = new Cargo(1);
		SimpleContainer buffer = new SimpleContainer(1);
		ConveyorComponentSource source = source(buffer, new ConveyorNetwork(List.of(cargo)));
		assertTrue(source.accept(new ItemStack(Items.DIRT, 64)).isEmpty(), "réseau");
		assertTrue(source.accept(new ItemStack(Items.DIRT, 40)).isEmpty(), "tampon");
		ItemStack rest = source.accept(new ItemStack(Items.DIRT, 30));
		assertEquals(6, rest.getCount(), "reste rendu : 24 entrent encore au tampon");
		assertEquals(64, count(cargo.inventory, Items.DIRT));
		assertEquals(64, count(buffer, Items.DIRT));
		assertFalse(source.fitsAfterPending(List.of(new ItemStack(Items.DIRT))));
	}

	/** Réservations de plusieurs objets : la simulation tient compte des cases vides partagées entre eux. */
	@Test
	void mixedReservationsShareEmptySlots() {
		Cargo cargo = new Cargo(2);
		SimpleContainer buffer = new SimpleContainer(1);
		ConveyorComponentSource source = source(buffer, new ConveyorNetwork(List.of(cargo)));
		assertTrue(source.canAccept(Items.IRON_INGOT));
		source.reserve(Items.IRON_INGOT);
		assertTrue(source.canAccept(Items.GOLD_INGOT));
		source.reserve(Items.GOLD_INGOT);
		assertTrue(source.canAccept(Items.COPPER_INGOT), "troisième objet : la case du tampon");
		source.reserve(Items.COPPER_INGOT);
		assertFalse(source.canAccept(Items.DIAMOND), "quatrième objet : plus aucune case vide");
		assertTrue(source.canAccept(Items.IRON_INGOT), "même objet : complète une pile réservée");
		source.commit();
		assertEquals(1, count(cargo.inventory, Items.IRON_INGOT));
		assertEquals(1, count(cargo.inventory, Items.GOLD_INGOT));
		assertEquals(1, count(buffer, Items.COPPER_INGOT));
	}

	/**
	 * {@link ConveyorNetwork#simulatePush} laisse exactement ce que {@link ConveyorNetwork#push} laisse, pile après pile, sur
	 * des réseaux tirés au hasard (piles partielles, cases filtrées, objets mélangés) ; la simulation ne modifie rien. Le dépôt groupé
	 * ({@link ConveyorNetwork#pushAll}) laisse les mêmes restes et le même contenu, emplacement par emplacement.
	 */
	@Test
	void simulatedPushMatchesRealPush() {
		simulatedPushMatchesRealPush(1, 4, 3);
	}

	/** La même égalité pour de longues listes, sur des cargos plus grands et avec des sortes qui ne diffèrent que par leurs composants. */
	@Test
	void simulatedPushOfALongListMatchesRealPush() {
		simulatedPushMatchesRealPush(16, 80, 12);
	}

	private static ItemStack randomStack(Random random, Item[] items) {
		Item item = items[random.nextInt(items.length)];
		ItemStack stack = new ItemStack(item, 1 + random.nextInt(item.getDefaultMaxStackSize()));
		if (random.nextInt(4) == 0) {
			stack.set(DataComponents.CUSTOM_NAME, Component.literal("Lot " + random.nextInt(3)));
		}
		return stack;
	}

	/** Listes de {@code min} à {@code max} piles, cargos de {@code size} emplacements au plus. */
	private static void simulatedPushMatchesRealPush(int min, int max, int size) {
		Random random = new Random(42L);
		Item[] items = {Items.IRON_INGOT, Items.STONE, Items.ENDER_PEARL, Items.DIAMOND, Items.SNOWBALL};
		for (int round = 0; round < 200; round++) {
			List<ConveyorEndpoint> endpoints = new ArrayList<>();
			int count = 1 + random.nextInt(3);
			for (int e = 0; e < count; e++) {
				if (random.nextInt(4) == 0) {
					IronOnly machine = new IronOnly();
					if (random.nextBoolean()) {
						machine.inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 1 + random.nextInt(64)));
					}
					endpoints.add(machine);
				} else {
					Cargo cargo = new Cargo(1 + random.nextInt(size));
					for (int slot = 0; slot < cargo.inventory.getContainerSize(); slot++) {
						if (random.nextInt(3) > 0) {
							cargo.inventory.setItem(slot, randomStack(random, items));
						}
					}
					endpoints.add(cargo);
				}
			}
			List<ItemStack> stacks = new ArrayList<>();
			for (int i = 0, n = min + random.nextInt(max - min + 1); i < n; i++) {
				stacks.add(randomStack(random, items));
			}
			ConveyorNetwork network = new ConveyorNetwork(endpoints);
			List<ItemStack> before = snapshot(endpoints);
			List<ConveyorEndpoint> twins = endpoints.stream().map(ConveyorComponentSourceTest::twin).toList();
			List<ItemStack> given = stacks.stream().map(ItemStack::copy).toList();
			List<ItemStack> grouped = new ConveyorNetwork(twins).pushAll(stacks, null, null);
			assertTrue(sameStacks(given, stacks), "les piles données ne changent pas (tour " + round + ")");
			List<ItemStack> simulated = network.simulatePush(stacks, null);
			assertTrue(sameStacks(before, snapshot(endpoints)), "la simulation ne modifie rien (tour " + round + ")");
			for (int i = 0; i < stacks.size(); i++) {
				ItemStack rest = network.push(stacks.get(i), null);
				assertEquals(rest.getCount(), simulated.get(i).getCount(), "tour " + round + ", pile " + i + " : " + stacks.get(i));
				assertTrue(rest.isEmpty() || ItemStack.isSameItemSameComponents(rest, simulated.get(i)));
				assertTrue(ItemStack.matches(rest, grouped.get(i)), "dépôt groupé, tour " + round + ", pile " + i + " : " + grouped.get(i));
			}
			assertTrue(sameStacks(snapshot(endpoints), snapshot(twins)), "contenu après un dépôt groupé (tour " + round + ")");
		}
	}

	/** Inventaire de même sorte et de même contenu. */
	private static ConveyorEndpoint twin(ConveyorEndpoint endpoint) {
		Container from = endpoint.conveyorInventory();
		ConveyorEndpoint twin = endpoint instanceof IronOnly ? new IronOnly() : new Cargo(from.getContainerSize());
		for (int slot = 0; slot < from.getContainerSize(); slot++) {
			twin.conveyorInventory().setItem(slot, from.getItem(slot).copy());
		}
		return twin;
	}

	private static List<ItemStack> snapshot(List<ConveyorEndpoint> endpoints) {
		List<ItemStack> copy = new ArrayList<>();
		for (ConveyorEndpoint endpoint : endpoints) {
			Container container = endpoint.conveyorInventory();
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				copy.add(container.getItem(slot).copy());
			}
		}
		return copy;
	}

	private static boolean sameStacks(List<ItemStack> a, List<ItemStack> b) {
		if (a.size() != b.size()) {
			return false;
		}
		for (int i = 0; i < a.size(); i++) {
			if (!ItemStack.matches(a.get(i), b.get(i))) {
				return false;
			}
		}
		return true;
	}
}
