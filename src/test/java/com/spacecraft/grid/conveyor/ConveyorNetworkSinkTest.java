package com.spacecraft.grid.conveyor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Puits du réseau de convoyeurs (chantier « sorter », connecteur en mode Éjecter) : les cargos d'abord, le puits ensuite ;
 * simulation identique à la poussée réelle, puits compris, et sans effet de bord ; place nulle ; réseaux combinés.
 */
class ConveyorNetworkSinkTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		try {
			new ItemStack(Items.STONE);
		} catch (NullPointerException notBound) {
			BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createLookup())
				.forEach(DataComponentInitializers.PendingComponents::apply);
		}
	}

	/** Cargo de test : le réseau peut tout y prendre et tout y déposer. */
	static final class Cargo implements ConveyorEndpoint {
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

	/** Puits de test : prend au plus {@code room} objets (toutes sortes), garde ce qu'il a reçu. */
	static final class Sink implements ConveyorSink {
		int room;
		final List<ItemStack> received = new ArrayList<>();
		int calls;

		Sink(int room) {
			this.room = room;
		}

		@Override
		public int conveyorSinkRoom() {
			return Math.max(0, room);
		}

		@Override
		public ItemStack acceptFromConveyor(ItemStack stack) {
			calls++;
			int taken = Math.min(conveyorSinkRoom(), stack.getCount());
			if (taken <= 0) {
				return stack.copy();
			}
			room -= taken;
			received.add(stack.copyWithCount(taken));
			return stack.copyWithCount(stack.getCount() - taken);
		}

		int count(Item item) {
			int total = 0;
			for (ItemStack stack : received) {
				if (stack.is(item)) {
					total += stack.getCount();
				}
			}
			return total;
		}
	}

	static int count(Container container, Item item) {
		int total = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			if (container.getItem(slot).is(item)) {
				total += container.getItem(slot).getCount();
			}
		}
		return total;
	}

	@Test
	void pushFillsEndpointsBeforeSinks() {
		Cargo cargo = new Cargo(1);
		cargo.inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 54));
		Sink sink = new Sink(100);
		// Le puits est listé avant le cargo dans aucun ordre particulier : les cargos passent toujours d'abord.
		ConveyorNetwork network = new ConveyorNetwork(List.of(cargo), List.of(), List.of(sink));
		ItemStack rest = network.push(new ItemStack(Items.COBBLESTONE, 20), null);
		assertTrue(rest.isEmpty(), "tout est placé : " + rest);
		assertEquals(64, count(cargo.inventory, Items.COBBLESTONE), "le cargo se remplit d'abord");
		assertEquals(10, sink.count(Items.COBBLESTONE), "le puits ne prend que le trop-plein");
	}

	@Test
	void pushSendsOverflowToSink() {
		Cargo cargo = new Cargo(1);
		cargo.inventory.setItem(0, new ItemStack(Items.DIRT, 64));
		Sink sink = new Sink(12);
		ConveyorNetwork network = new ConveyorNetwork(List.of(cargo), List.of(), List.of(sink));
		ItemStack rest = network.push(new ItemStack(Items.COBBLESTONE, 20), null);
		assertEquals(8, rest.getCount(), "reste rendu au-delà de la place du puits");
		assertTrue(rest.is(Items.COBBLESTONE), "même sorte rendue");
		assertEquals(12, sink.count(Items.COBBLESTONE), "puits rempli à sa place");
		assertEquals(64, count(cargo.inventory, Items.DIRT), "cargo inchangé");
	}

	@Test
	void simulatePushMatchesPushWithSinks() {
		Random random = new Random(20261216L);
		Item[] kinds = {Items.COBBLESTONE, Items.RAW_IRON, Items.DIRT, Items.ENDER_PEARL};
		for (int round = 0; round < 200; round++) {
			int slots = 1 + random.nextInt(3);
			int sinkRoom = random.nextInt(40);
			int secondRoom = random.nextInt(10);
			List<ItemStack> initial = new ArrayList<>();
			for (int slot = 0; slot < slots; slot++) {
				Item kind = kinds[random.nextInt(kinds.length)];
				initial.add(random.nextBoolean() ? ItemStack.EMPTY : new ItemStack(kind, 1 + random.nextInt(kind.getDefaultMaxStackSize())));
			}
			List<ItemStack> stacks = new ArrayList<>();
			for (int i = 0, n = 1 + random.nextInt(5); i < n; i++) {
				Item kind = kinds[random.nextInt(kinds.length)];
				stacks.add(new ItemStack(kind, 1 + random.nextInt(kind.getDefaultMaxStackSize())));
			}

			Cargo simulatedCargo = cargoWith(initial);
			ConveyorNetwork simulated = new ConveyorNetwork(List.of(simulatedCargo), List.of(), List.of(new Sink(sinkRoom), new Sink(secondRoom)));
			List<ItemStack> predicted = simulated.simulatePush(stacks, null);

			Cargo realCargo = cargoWith(initial);
			ConveyorNetwork real = new ConveyorNetwork(List.of(realCargo), List.of(), List.of(new Sink(sinkRoom), new Sink(secondRoom)));
			for (int i = 0; i < stacks.size(); i++) {
				ItemStack rest = real.push(stacks.get(i), null);
				assertEquals(predicted.get(i).getCount(), rest.getCount(), "tour " + round + ", pile " + i + " : simulation " + predicted.get(i)
					+ ", poussée " + rest);
			}
		}
	}

	@Test
	void simulatePushHasNoSideEffect() {
		Cargo cargo = new Cargo(1);
		cargo.inventory.setItem(0, new ItemStack(Items.DIRT, 64));
		Sink sink = new Sink(30);
		ConveyorNetwork network = new ConveyorNetwork(List.of(cargo), List.of(), List.of(sink));
		List<ItemStack> rests = network.simulatePush(List.of(new ItemStack(Items.COBBLESTONE, 20), new ItemStack(Items.RAW_IRON, 20)), null);
		assertEquals(0, rests.get(0).getCount(), "première pile au puits (simulée)");
		assertEquals(10, rests.get(1).getCount(), "place du puits partagée entre les piles de la simulation");
		assertEquals(30, sink.conveyorSinkRoom(), "place du puits intacte");
		assertEquals(0, sink.calls, "le puits n'a reçu aucun objet");
		assertEquals(64, count(cargo.inventory, Items.DIRT), "cargo intact");
	}

	@Test
	void sinkRoomZeroRefusesAll() {
		Sink sink = new Sink(0);
		ConveyorNetwork network = new ConveyorNetwork(List.of(), List.of(), List.of(sink));
		ItemStack rest = network.push(new ItemStack(Items.COBBLESTONE, 7), null);
		assertEquals(7, rest.getCount(), "tout est rendu");
		assertTrue(sink.received.isEmpty(), "rien reçu");
		assertEquals(0, sink.calls, "un puits sans place n'est pas sollicité (revue M4)");
		assertEquals(7, network.simulatePush(List.of(new ItemStack(Items.COBBLESTONE, 7)), null).getFirst().getCount(), "simulation : refus");
	}

	@Test
	void combineKeepsSinks() {
		Sink a = new Sink(5);
		Sink b = new Sink(5);
		ConveyorNetwork first = new ConveyorNetwork(List.of(new Cargo(1)), List.of(), List.of(a));
		ConveyorNetwork second = new ConveyorNetwork(List.of(new Cargo(1)), List.of(), List.of(b));
		ConveyorNetwork combined = ConveyorNetwork.combine(List.of(first, second));
		assertEquals(List.of(a, b), combined.sinks(), "puits des deux réseaux, dans l'ordre");
		assertEquals(2, combined.endpoints().size(), "cargos des deux réseaux");
		assertTrue(new ConveyorNetwork(List.of()).sinks().isEmpty(), "ancien constructeur : aucun puits");
	}

	private static Cargo cargoWith(List<ItemStack> initial) {
		Cargo cargo = new Cargo(initial.size());
		for (int slot = 0; slot < initial.size(); slot++) {
			cargo.inventory.setItem(slot, initial.get(slot).copy());
		}
		return cargo;
	}
}
