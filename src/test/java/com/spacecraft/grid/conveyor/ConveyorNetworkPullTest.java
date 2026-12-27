package com.spacecraft.grid.conveyor;

import static com.spacecraft.grid.conveyor.ConveyorNetworkSinkTest.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Demande d'objets au réseau ({@link ConveyorNetwork#pull}) : une cible pleine ne fait lire aucun inventaire, et est servie de nouveau dès
 * qu'une place se libère ; seuls les objets demandés font consulter le droit de sortie ; {@link ItemTransfer#hasRoom} dit « plein »
 * exactement quand aucun objet n'entre.
 */
class ConveyorNetworkPullTest {
	private static final Item[] KINDS = {Items.COBBLESTONE, Items.RAW_IRON, Items.ENDER_PEARL, Items.IRON_SWORD};

	@BeforeAll
	static void bootstrap() {
		ConveyorNetworkSinkTest.bootstrap();
	}

	/** Cargo qui compte les lectures de son inventaire et les questions sur son droit de sortie. */
	private static final class CountedCargo implements ConveyorEndpoint {
		final SimpleContainer inventory;
		int reads;
		int questions;

		CountedCargo(ItemStack... stacks) {
			inventory = new SimpleContainer(stacks);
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
			return true;
		}
	}

	@Test
	void fullTargetReadsNothingThenIsServedAgain() {
		CountedCargo cargo = new CountedCargo(new ItemStack(Items.RAW_IRON, 40));
		ConveyorNetwork network = new ConveyorNetwork(List.of(cargo));
		SimpleContainer target = new SimpleContainer(new ItemStack(Items.RAW_IRON, 64), ItemStack.EMPTY);
		assertEquals(0, network.pull(stack -> stack.is(Items.RAW_IRON), 64, null, target, 0, 1), "emplacement plein");
		assertEquals(0, cargo.reads, "aucun inventaire lu pour une cible pleine, même si l'emplacement voisin est vide");

		target.setItem(0, new ItemStack(Items.RAW_IRON, 50));
		assertEquals(14, network.pull(stack -> stack.is(Items.RAW_IRON), 64, null, target, 0, 1), "place libérée : complétée aussitôt");
		assertEquals(64, count(target, Items.RAW_IRON));
		assertEquals(26, count(cargo.inventory, Items.RAW_IRON), "le reste est dans le cargo");

		target.setItem(0, ItemStack.EMPTY);
		assertEquals(26, network.pull(stack -> stack.is(Items.RAW_IRON), 64, null, target, 0, 1), "emplacement vidé : servi aussitôt");
	}

	@Test
	void onlyWantedItemsAskForTheRightToLeave() {
		CountedCargo cargo = new CountedCargo(new ItemStack(Items.DIRT, 64), new ItemStack(Items.RAW_IRON, 3), ItemStack.EMPTY,
			new ItemStack(Items.TORCH, 64));
		SimpleContainer target = new SimpleContainer(1);
		assertEquals(3, new ConveyorNetwork(List.of(cargo)).pull(stack -> stack.is(Items.RAW_IRON), 64, null, target, 0, 1));
		assertEquals(1, cargo.questions, "droit de sortie demandé pour le seul objet voulu");
	}

	@Test
	void hasRoomExactlyWhenSomethingFits() {
		Random random = new Random(3L);
		int full = 0;
		for (int round = 0; round < 5_000; round++) {
			SimpleContainer container = new SimpleContainer(3);
			for (int slot = 0; slot < 3; slot++) {
				Item kind = KINDS[random.nextInt(KINDS.length)];
				int max = kind.getDefaultMaxStackSize();
				container.setItem(slot, random.nextInt(12) == 0 ? ItemStack.EMPTY : new ItemStack(kind, random.nextInt(4) > 0 ? max : 1 + random.nextInt(max)));
			}
			int from = random.nextInt(3);
			int to = from + random.nextInt(4 - from);
			boolean fits = false;
			for (Item kind : KINDS) {
				fits |= ItemTransfer.spaceFor(container, from, to, new ItemStack(kind)) > 0;
			}
			assertEquals(fits, ItemTransfer.hasRoom(container, from, to), "tour " + round + ", emplacements " + from + " à " + to + " de " + container);
			full += fits ? 0 : 1;
		}
		assertTrue(full > 500 && full < 4_500, "cibles pleines et non pleines essayées : " + full);
		assertFalse(ItemTransfer.hasRoom(new SimpleContainer(1), 0, 0), "plage vide");
	}
}
