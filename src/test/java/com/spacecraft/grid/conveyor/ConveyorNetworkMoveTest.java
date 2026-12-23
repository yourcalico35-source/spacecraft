package com.spacecraft.grid.conveyor;

import static com.spacecraft.grid.conveyor.ConveyorNetworkSinkTest.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.grid.conveyor.ConveyorNetworkSinkTest.Cargo;
import com.spacecraft.grid.conveyor.ConveyorNetworkSinkTest.Sink;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Passage de l'arrière vers l'avant d'un trieur ({@link ConveyorNetwork#moveTo}) : filtre et budget, conservation des objets,
 * inventaires communs aux deux côtés jamais sources, refus quand l'avant est plein, plafond des refus, puits jamais sources.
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
}
