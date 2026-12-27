package com.spacecraft.grid.conveyor;

import static com.spacecraft.grid.conveyor.ConveyorNetworkSinkTest.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.grid.conveyor.ConveyorNetworkSinkTest.Cargo;
import com.spacecraft.grid.conveyor.ConveyorNetworkSinkTest.Sink;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Passage de l'arrière vers l'avant d'un trieur ({@link ConveyorNetwork#moveTo}) : filtre et budget, conservation des objets,
 * inventaires communs aux deux côtés jamais sources, refus quand l'avant est plein, plafond des refus, puits jamais sources ; une
 * liste noire, qui laisse presque tout passer, ne coûte pas plus par passage et ne s'enlise pas derrière les refus.
 */
class ConveyorNetworkMoveTest {
	private static final int REFUSALS = 4;

	@BeforeAll
	static void bootstrap() {
		ConveyorNetworkSinkTest.bootstrap();
	}

	private static Predicate<ItemStack> only(Item item) {
		return stack -> stack.is(item);
	}

	@Test
	void moveToHonoursFilterAndBudget() {
		Cargo back = new Cargo(3);
		back.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 40));
		back.inventory.setItem(1, new ItemStack(Items.RAW_IRON, 40));
		back.inventory.setItem(2, new ItemStack(Items.COBBLESTONE, 20));
		Cargo front = new Cargo(4);
		ConveyorNetwork backNetwork = new ConveyorNetwork(List.of(back));
		ConveyorNetwork frontNetwork = new ConveyorNetwork(List.of(front));

		ConveyorNetwork.MoveResult first = backNetwork.moveTo(frontNetwork, only(Items.COBBLESTONE), 32, REFUSALS, null);
		assertEquals(32, first.moved(), "budget du cycle");
		assertFalse(first.refused(), "aucun refus");
		assertEquals(32, count(front.inventory, Items.COBBLESTONE), "pierre taillée à l'avant");
		assertEquals(0, count(front.inventory, Items.RAW_IRON), "le fer, hors filtre, ne passe pas");

		ConveyorNetwork.MoveResult second = backNetwork.moveTo(frontNetwork, only(Items.COBBLESTONE), 32, REFUSALS, null);
		assertEquals(28, second.moved(), "le reste de la pierre");
		assertEquals(0, count(back.inventory, Items.COBBLESTONE), "plus de pierre à l'arrière");
		assertEquals(40, count(back.inventory, Items.RAW_IRON), "le fer reste à l'arrière");
		assertEquals(0, backNetwork.moveTo(frontNetwork, only(Items.COBBLESTONE), 32, REFUSALS, null).moved(), "rien à trier");
		assertEquals(0, backNetwork.moveTo(frontNetwork, stack -> false, 32, REFUSALS, null).moved(), "filtre vide : rien ne passe");
	}

	@Test
	void moveToConservesItems() {
		Cargo back = new Cargo(2);
		back.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		back.inventory.setItem(1, new ItemStack(Items.COBBLESTONE, 64));
		Cargo front = new Cargo(1);
		front.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 50));
		Sink sink = new Sink(5);
		ConveyorNetwork backNetwork = new ConveyorNetwork(List.of(back));
		ConveyorNetwork frontNetwork = new ConveyorNetwork(List.of(front), List.of(), List.of(sink));
		int before = count(back.inventory, Items.COBBLESTONE) + count(front.inventory, Items.COBBLESTONE);
		ConveyorNetwork.MoveResult result = backNetwork.moveTo(frontNetwork, only(Items.COBBLESTONE), 64, REFUSALS, null);
		assertEquals(19, result.moved(), "14 au cargo, 5 au puits");
		assertTrue(result.refused(), "le reste est refusé");
		int after = count(back.inventory, Items.COBBLESTONE) + count(front.inventory, Items.COBBLESTONE) + sink.count(Items.COBBLESTONE);
		assertEquals(before, after, "ni perte ni duplication");
	}

	/** L'éjection a son propre plafond : {@code max} ne compte que ce qui se range, et une pile entière part d'un coup au puits. */
	@Test
	void moveToEjectsBeyondTheSortingBudget() {
		Cargo back = new Cargo(12);
		for (int slot = 0; slot < 12; slot++) {
			back.inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		}
		Sink sink = new Sink(10_000);
		ConveyorNetwork backNetwork = new ConveyorNetwork(List.of(back));
		ConveyorNetwork frontNetwork = new ConveyorNetwork(List.of(), List.of(), List.of(sink));
		assertEquals(10_000, frontNetwork.sinkRoom(null), "place des puits de l'avant");
		assertEquals(0, backNetwork.sinkRoom(null), "aucun puits à l'arrière");
		ConveyorNetwork.MoveResult result = backNetwork.moveTo(frontNetwork, only(Items.COBBLESTONE), 32, 640, REFUSALS, null, 0);
		assertEquals(640, result.moved(), "plafond d'éjection, pas celui du tri");
		assertEquals(640, sink.count(Items.COBBLESTONE), "détruits");
		assertEquals(12 * 64 - 640, count(back.inventory, Items.COBBLESTONE), "ni perte ni duplication");
	}

	/** Deux connecteurs Éjecter au bout du même réseau : leurs places s'ajoutent, le même passage détruit deux fois plus. */
	@Test
	void twoSinksEjectTwiceAsMuch() {
		Cargo back = new Cargo(24);
		for (int slot = 0; slot < 24; slot++) {
			back.inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		}
		Sink first = new Sink(640);
		Sink second = new Sink(640);
		ConveyorNetwork frontNetwork = new ConveyorNetwork(List.of(), List.of(), List.of(first, second));
		ConveyorNetwork.MoveResult result = new ConveyorNetwork(List.of(back)).moveTo(frontNetwork, only(Items.COBBLESTONE), 32, REFUSALS, null);
		assertEquals(1_280, result.moved(), "les deux places");
		assertEquals(640, first.count(Items.COBBLESTONE), "premier connecteur");
		assertEquals(640, second.count(Items.COBBLESTONE), "second connecteur");
		assertEquals(24 * 64 - 1_280, count(back.inventory, Items.COBBLESTONE), "ni perte ni duplication");
	}

	/** Tant qu'un inventaire de l'avant prend la sorte, rien ne va au puits et le tri garde sa vitesse ; plein, le reste part au puits. */
	@Test
	void moveToEjectsOnlyWhatTheFrontRefuses() {
		Cargo back = new Cargo(3);
		back.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		back.inventory.setItem(1, new ItemStack(Items.COBBLESTONE, 64));
		back.inventory.setItem(2, new ItemStack(Items.RAW_IRON, 10));
		Cargo front = new Cargo(2);
		front.inventory.setItem(1, new ItemStack(Items.RAW_IRON, 60));
		Sink sink = new Sink(10_000);
		ConveyorNetwork backNetwork = new ConveyorNetwork(List.of(back));
		ConveyorNetwork frontNetwork = new ConveyorNetwork(List.of(front), List.of(), List.of(sink));
		ConveyorNetwork.MoveResult first = backNetwork.moveTo(frontNetwork, stack -> true, 32, 640, REFUSALS, null, 0);
		assertEquals(32, first.moved(), "plafond du tri inchangé");
		ConveyorNetwork.MoveResult second = backNetwork.moveTo(frontNetwork, stack -> true, 32, 640, REFUSALS, null, 0);
		assertEquals(32, second.moved(), "la place qui reste");
		assertTrue(sink.received.isEmpty(), "rien d'éjecté tant que l'avant a de la place");
		ConveyorNetwork.MoveResult third = backNetwork.moveTo(frontNetwork, stack -> true, 32, 640, REFUSALS, null, 0);
		assertEquals(64 + 10, third.moved(), "avant plein : la pierre part, le fer finit la pile entamée puis part");
		assertEquals(64, count(front.inventory, Items.COBBLESTONE), "pierre rangée");
		assertEquals(64, count(front.inventory, Items.RAW_IRON), "fer rangé");
		assertEquals(64, sink.count(Items.COBBLESTONE), "pierre détruite");
		assertEquals(6, sink.count(Items.RAW_IRON), "fer détruit");
		assertFalse(third.refused(), "rien d'arrêté");
	}

	@Test
	void moveToSkipsSharedEndpoints() {
		Cargo shared = new Cargo(1);
		shared.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 30));
		Cargo back = new Cargo(1);
		back.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 10));
		Cargo front = new Cargo(2);
		// Vue combinée à travers un connecteur verrouillé : le cargo partagé est des deux côtés.
		ConveyorNetwork backNetwork = new ConveyorNetwork(List.of(shared, back));
		ConveyorNetwork frontNetwork = new ConveyorNetwork(List.of(front, shared));
		ConveyorNetwork.MoveResult result = backNetwork.moveTo(frontNetwork, only(Items.COBBLESTONE), 64, REFUSALS, null);
		assertEquals(10, result.moved(), "seul le cargo propre à l'arrière est une source");
		assertEquals(0, count(back.inventory, Items.COBBLESTONE), "cargo propre à l'arrière vidé");
		// Le cargo commun peut recevoir (il est aussi à l'avant), jamais céder : sa pierre et celle de l'avant font 30 + 10.
		assertEquals(40, count(shared.inventory, Items.COBBLESTONE) + count(front.inventory, Items.COBBLESTONE), "rien pris au cargo commun");
		assertTrue(count(shared.inventory, Items.COBBLESTONE) >= 30, "cargo commun jamais source");
		assertEquals(0, backNetwork.moveTo(backNetwork, only(Items.COBBLESTONE), 64, REFUSALS, null).moved(), "même réseau : rien ne bouge");
	}

	@Test
	void moveToReportsRefusalWhenFrontFull() {
		Cargo back = new Cargo(1);
		back.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 10));
		Cargo front = new Cargo(1);
		front.inventory.setItem(0, new ItemStack(Items.DIRT, 64));
		ConveyorNetwork.MoveResult result = new ConveyorNetwork(List.of(back)).moveTo(new ConveyorNetwork(List.of(front)), only(Items.COBBLESTONE),
			32, REFUSALS, null);
		assertEquals(0, result.moved(), "rien ne passe");
		assertTrue(result.refused(), "refus signalé");
		assertEquals(10, count(back.inventory, Items.COBBLESTONE), "rien perdu");
	}

	@Test
	void moveToStopsAfterMaxRefusals() {
		Item[] kinds = {Items.COBBLESTONE, Items.DIRT, Items.SAND, Items.GRAVEL, Items.RAW_IRON, Items.RAW_GOLD};
		Cargo back = new Cargo(kinds.length);
		for (int slot = 0; slot < kinds.length; slot++) {
			back.inventory.setItem(slot, new ItemStack(kinds[slot], 3));
		}
		// L'avant n'accepte que l'or brut, placé en dernier : quatre sortes refusées arrêtent le cycle avant lui.
		ConveyorEndpoint goldOnly = new ConveyorEndpoint() {
			final net.minecraft.world.SimpleContainer inventory = new net.minecraft.world.SimpleContainer(1);

			@Override
			public net.minecraft.world.Container conveyorInventory() {
				return inventory;
			}

			@Override
			public boolean canConveyorExtract(int slot) {
				return false;
			}

			@Override
			public boolean canConveyorInsert(int slot, ItemStack stack) {
				return stack.is(Items.RAW_GOLD);
			}
		};
		ConveyorNetwork backNetwork = new ConveyorNetwork(List.of(back));
		ConveyorNetwork frontNetwork = new ConveyorNetwork(List.of(goldOnly));
		ConveyorNetwork.MoveResult stopped = backNetwork.moveTo(frontNetwork, stack -> true, 32, REFUSALS, null);
		assertEquals(0, stopped.moved(), "arrêt après quatre refus, avant l'or");
		assertTrue(stopped.refused(), "refus signalé");
		ConveyorNetwork.MoveResult wide = backNetwork.moveTo(frontNetwork, stack -> true, 32, kinds.length, null);
		assertEquals(3, wide.moved(), "avec un plafond plus large, l'or passe");
	}

	/** Inventaire qui compte ses lectures et les questions sur son droit de sortie ; n'accepte que {@code accepted} (null : tout). */
	private static final class Counted implements ConveyorEndpoint {
		final SimpleContainer inventory;
		final @Nullable Item accepted;
		int reads;
		int questions;

		Counted(int slots, @Nullable Item accepted) {
			this.inventory = new SimpleContainer(slots);
			this.accepted = accepted;
		}

		@Override
		public Container conveyorInventory() {
			reads++;
			return inventory;
		}

		@Override
		public boolean canConveyorExtract(int slot) {
			questions++;
			return true;
		}

		@Override
		public boolean canConveyorInsert(int slot, ItemStack stack) {
			return accepted == null || stack.is(accepted);
		}
	}

	/** Passages qu'il faut pour vider l'or de {@code back}, chacun borné : autant d'essais à l'avant quel que soit le sens du filtre. */
	private static int passesUntilGold(Counted back, SorterFilter filter) {
		Counted front = new Counted(1, Items.RAW_GOLD);
		ConveyorNetwork backNetwork = new ConveyorNetwork(List.of(back));
		ConveyorNetwork frontNetwork = new ConveyorNetwork(List.of(front));
		int cursor = 0;
		for (int pass = 1; pass <= back.inventory.getContainerSize(); pass++) {
			front.reads = 0;
			back.questions = 0;
			ConveyorNetwork.MoveResult result = backNetwork.moveTo(frontNetwork, filter::matches, 32, 640, REFUSALS, null, cursor);
			cursor = result.cursor();
			// Un essai lit l'avant deux fois (piles à compléter, emplacements vides) ; la cause du refus, une fois. L'or en plus.
			assertTrue(front.reads <= 2 * (REFUSALS + 1) + 1, "lectures de l'avant au passage " + pass + " : " + front.reads);
			assertTrue(back.questions <= REFUSALS + 1, "droits de sortie demandés au passage " + pass + " : " + back.questions);
			if (result.moved() > 0) {
				assertEquals(3, count(front.inventory, Items.RAW_GOLD), "l'or passe");
				return pass;
			}
		}
		throw new AssertionError("l'or n'est jamais passé : le curseur s'enlise derrière les refus");
	}

	@Test
	void blacklistCostsNoMoreAndNeverStarves() {
		List<Item> kinds = BuiltInRegistries.ITEM.stream().filter(item -> item != Items.AIR && item != Items.RAW_GOLD && item != Items.DIRT).limit(40)
			.toList();
		Counted back = new Counted(kinds.size() + 2, null);
		for (int slot = 0; slot < kinds.size(); slot++) {
			back.inventory.setItem(slot, new ItemStack(kinds.get(slot)));
		}
		back.inventory.setItem(kinds.size(), new ItemStack(Items.DIRT, 5));
		back.inventory.setItem(kinds.size() + 1, new ItemStack(Items.RAW_GOLD, 3));
		SorterFilter blacklist = new SorterFilter();
		blacklist.setBlacklist(true);
		blacklist.add(Items.DIRT);
		// Quarante sortes refusées, quatre par passage : l'or, tout au bout, passe au onzième.
		assertEquals(11, passesUntilGold(back, blacklist), "passages en liste noire");
		assertEquals(5, count(back.inventory, Items.DIRT), "objet bloqué resté à l'arrière");

		// Témoin : une liste blanche pleine (dix-sept sortes refusées et l'or) suit les mêmes bornes.
		back.inventory.setItem(kinds.size() + 1, new ItemStack(Items.RAW_GOLD, 3));
		SorterFilter whitelist = new SorterFilter();
		kinds.stream().limit(SorterFilter.SIZE - 1).forEach(whitelist::add);
		whitelist.add(Items.RAW_GOLD);
		assertEquals(5, passesUntilGold(back, whitelist), "passages en liste blanche");
	}

	@Test
	void blockedItemsNeverAskForTheRightToLeave() {
		Counted back = new Counted(3, null);
		back.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		back.inventory.setItem(1, new ItemStack(Items.RAW_IRON, 3));
		back.inventory.setItem(2, new ItemStack(Items.COBBLESTONE, 64));
		SorterFilter blacklist = new SorterFilter();
		blacklist.setBlacklist(true);
		blacklist.add(Items.COBBLESTONE);
		Cargo front = new Cargo(4);
		ConveyorNetwork.MoveResult result = new ConveyorNetwork(List.of(back)).moveTo(new ConveyorNetwork(List.of(front)), blacklist::matches, 32,
			REFUSALS, null);
		assertEquals(3, result.moved(), "tout sauf la pierre taillée");
		assertEquals(0, count(front.inventory, Items.COBBLESTONE), "la pierre taillée ne passe pas");
		assertEquals(1, back.questions, "droit de sortie demandé pour le seul objet permis");
	}

	@Test
	void moveToNeverPullsFromSinks() {
		Cargo back = new Cargo(1);
		back.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 5));
		Sink backSink = new Sink(64);
		Cargo front = new Cargo(1);
		ConveyorNetwork backNetwork = new ConveyorNetwork(List.of(back), List.of(), List.of(backSink));
		ConveyorNetwork.MoveResult result = backNetwork.moveTo(new ConveyorNetwork(List.of(front)), only(Items.COBBLESTONE), 32, REFUSALS, null);
		assertEquals(5, result.moved(), "la pierre passe à l'avant");
		assertEquals(5, count(front.inventory, Items.COBBLESTONE), "au cargo de l'avant");
		assertEquals(0, backSink.calls, "le puits de l'arrière n'est ni une source ni une destination");
	}

	/**
	 * Bas débit d'éjection : le passage suivant reprend après l'emplacement où le plafond a été atteint. La première sorte, remise à chaque
	 * passage, n'affame pas les autres.
	 */
	@Test
	void moveToServesEveryKindAtALowEjectionRate() {
		Item[] kinds = {Items.COBBLESTONE, Items.DIRT, Items.GRAVEL};
		ConveyorNetworkSinkTest.Cargo back = new ConveyorNetworkSinkTest.Cargo(kinds.length);
		ConveyorNetworkSinkTest.Sink sink = new ConveyorNetworkSinkTest.Sink(1_000);
		ConveyorNetwork backNetwork = new ConveyorNetwork(List.of(back));
		ConveyorNetwork frontNetwork = new ConveyorNetwork(List.of(), List.of(), List.of(sink));
		int cursor = 0;
		for (int pass = 0; pass < 9; pass++) {
			for (int slot = 0; slot < kinds.length; slot++) {
				back.inventory.setItem(slot, new ItemStack(kinds[slot], 64));
			}
			ConveyorNetwork.MoveResult result = backNetwork.moveTo(frontNetwork, stack -> true, 32, 8, REFUSALS, null, cursor);
			assertEquals(8, result.moved(), "plafond du passage " + pass);
			cursor = result.cursor();
		}
		for (Item kind : kinds) {
			assertEquals(24, sink.count(kind), "part de " + kind);
		}
	}

	/**
	 * Trieur entre un réseau amarré à un vaisseau et un puits : le cargo du vaisseau va aux inventaires de l'avant, jamais au puits ; la même
	 * sorte, venue du cargo de la construction du trieur, y va, même rencontrée après.
	 */
	@Test
	void moveToNeverEjectsFromADockedShip() {
		ConveyorNetworkSinkTest.Cargo docked = new ConveyorNetworkSinkTest.Cargo(1);
		ConveyorNetworkSinkTest.Cargo own = new ConveyorNetworkSinkTest.Cargo(1);
		docked.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		own.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 40));
		ConveyorNetworkSinkTest.Sink sink = new ConveyorNetworkSinkTest.Sink(1_000);
		ConveyorNetwork ownNetwork = new ConveyorNetwork(List.of(own));
		// Le vaisseau d'abord : son cargo est rencontré le premier.
		ConveyorNetwork back = ConveyorNetwork.combine(List.of(List.of(new ConveyorNetwork(List.of(docked))), List.of(ownNetwork))).get(1);
		ConveyorNetwork.MoveResult result = back.moveTo(new ConveyorNetwork(List.of(), List.of(), List.of(sink)), stack -> true, 32, 640, REFUSALS, null, 0);
		assertEquals(40, result.moved(), "seulement le cargo de la construction");
		assertEquals(64, ConveyorNetworkSinkTest.count(docked.inventory, Items.COBBLESTONE), "cargo du vaisseau intact");
		ConveyorNetwork.MoveResult again = back.moveTo(new ConveyorNetwork(List.of(), List.of(), List.of(sink)), stack -> true, 32, 640, REFUSALS, null, 0);
		assertEquals(0, again.moved(), "rien d'autre");
		assertEquals(ConveyorNetwork.Blockage.NO_DESTINATION, again.blockage(), "un puits n'est pas une destination pour le vaisseau");
		ConveyorNetworkSinkTest.Cargo front = new ConveyorNetworkSinkTest.Cargo(1);
		assertEquals(32, back.moveTo(new ConveyorNetwork(List.of(front), List.of(), List.of(sink)), stack -> true, 32, 640, REFUSALS, null, 0).moved(),
			"cargos toujours partagés : le vaisseau remplit ceux de l'avant");
		assertEquals(40, sink.count(Items.COBBLESTONE), "puits : rien du vaisseau");
	}
}
