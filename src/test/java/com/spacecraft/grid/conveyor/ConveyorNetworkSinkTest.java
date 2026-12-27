package com.spacecraft.grid.conveyor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Puits du réseau de convoyeurs (chantier « sorter », connecteur en mode Éjecter) : les cargos d'abord, le puits ensuite ;
 * simulation identique à la poussée réelle, puits compris, et sans effet de bord ; place nulle ; réseaux combinés, amarrage compris ;
 * inventaire indisponible.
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

	/** Deux réseaux d'une même construction (articulation) : cargos et puits en commun. */
	@Test
	void combineKeepsSinksOfOneConstruction() {
		Sink a = new Sink(5);
		Sink b = new Sink(5);
		ConveyorNetwork first = new ConveyorNetwork(List.of(new Cargo(1)), List.of(), List.of(a));
		ConveyorNetwork second = new ConveyorNetwork(List.of(new Cargo(1)), List.of(), List.of(b));
		List<ConveyorNetwork> combined = ConveyorNetwork.combine(List.of(List.of(first, second)));
		assertEquals(1, combined.size(), "une construction, une vue");
		assertEquals(List.of(a, b), combined.getFirst().sinks(), "puits des deux réseaux, dans l'ordre");
		assertEquals(2, combined.getFirst().endpoints().size(), "cargos des deux réseaux");
		assertTrue(new ConveyorNetwork(List.of()).sinks().isEmpty(), "ancien constructeur : aucun puits");
	}

	/** Deux constructions amarrées : cargos en commun, mais chacune n'a que ses propres puits, dans les deux sens. */
	@Test
	void combineKeepsSinksOnTheirSideOfADocking() {
		Cargo cargoA = cargoWith(List.of(new ItemStack(Items.DIRT, 64)));
		Cargo cargoB = cargoWith(List.of(new ItemStack(Items.DIRT, 44)));
		Sink a = new Sink(100);
		Sink b = new Sink(100);
		List<ConveyorNetwork> views = ConveyorNetwork.combine(List.of(List.of(new ConveyorNetwork(List.of(cargoA), List.of(), List.of(a))),
			List.of(new ConveyorNetwork(List.of(cargoB), List.of(), List.of(b)))));
		ConveyorNetwork fromA = views.get(0);
		ConveyorNetwork fromB = views.get(1);
		assertTrue(fromA.sameAs(fromB) && fromB.sameAs(fromA), "un même réseau, deux vues");
		assertEquals(List.of(cargoA, cargoB), fromA.endpoints(), "cargos partagés");
		assertEquals(fromA.endpoints(), fromB.endpoints(), "cargos partagés, vus de l'autre côté");
		assertEquals(List.of(a), fromA.sinks(), "puits de A seulement");
		assertEquals(List.of(b), fromB.sinks(), "puits de B seulement");
		assertEquals(0, fromB.push(new ItemStack(Items.DIRT, 25), null).getCount(), "B : au cargo, puis à son puits");
		assertEquals(64, count(cargoB.inventory, Items.DIRT), "cargo complété");
		assertEquals(5, b.count(Items.DIRT), "trop-plein de B au puits de B");
		assertEquals(0, a.calls, "jamais au puits de A");
		assertEquals(0, fromA.push(new ItemStack(Items.DIRT, 7), null).getCount(), "A : son puits");
		assertEquals(7, a.count(Items.DIRT), "trop-plein de A au puits de A");
		assertEquals(5, b.count(Items.DIRT), "rien de plus au puits de B");
	}

	/** Cargo d'un bloc retiré ou déchargé : le réseau ne sait plus s'il a de la place. */
	static final class LostCargo extends BlockEntity implements ConveyorEndpoint {
		final SimpleContainer inventory = new SimpleContainer(1);
		boolean deposits = true;

		LostCargo() {
			super(BlockEntityTypes.BARREL, BlockPos.ZERO, Blocks.BARREL.defaultBlockState());
			setRemoved();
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
			return deposits;
		}

		@Override
		public boolean takesDeposits() {
			return deposits;
		}
	}

	/**
	 * Un inventaire indisponible n'est pas un inventaire plein : rien ne va aux puits tant qu'il manque, par aucun chemin (poussée seule,
	 * longue liste, simulation, trieur). Une machine, qui ne prend jamais de dépôt, ne retient rien.
	 */
	@Test
	void unavailableStorageKeepsItemsFromTheSinks() {
		Cargo full = cargoWith(List.of(new ItemStack(Items.DIRT, 64)));
		LostCargo lost = new LostCargo();
		Sink sink = new Sink(100_000);
		ConveyorNetwork network = new ConveyorNetwork(List.of(full, lost), List.of(), List.of(sink));
		assertEquals(lost, network.unavailableStorage(null), "inventaire manquant");
		assertEquals(0, network.sinkRoom(null), "aucune place");
		assertEquals(20, network.push(new ItemStack(Items.COBBLESTONE, 20), null).getCount(), "poussée : tout est rendu");
		List<ItemStack> many = Collections.nCopies(200, new ItemStack(Items.COBBLESTONE, 64));
		assertEquals(200 * 64, total(network.pushAll(many, null, null)), "longue liste : tout est rendu");
		assertEquals(200 * 64, total(network.simulatePush(many, null)), "longue liste simulée");
		assertEquals(20, network.simulatePush(List.of(new ItemStack(Items.COBBLESTONE, 20)), null).getFirst().getCount(), "simulation");
		Cargo back = cargoWith(List.of(new ItemStack(Items.COBBLESTONE, 64)));
		ConveyorNetwork.MoveResult moved = new ConveyorNetwork(List.of(back)).moveTo(network, stack -> true, 32, 640, 4, null, 0);
		assertEquals(0, moved.moved(), "trieur : rien ne passe");
		assertEquals(ConveyorNetwork.Blockage.FULL, moved.blockage(), "trieur : l'avant ne prend pas");
		assertEquals(64, count(back.inventory, Items.COBBLESTONE), "source intacte");
		assertEquals(0, sink.calls, "puits jamais sollicité");
		lost.deposits = false;
		assertEquals(0, network.push(new ItemStack(Items.COBBLESTONE, 20), null).getCount(), "machine indisponible : le puits prend");
		assertEquals(20, sink.count(Items.COBBLESTONE), "au puits");
	}

	private static int total(List<ItemStack> stacks) {
		return stacks.stream().mapToInt(ItemStack::getCount).sum();
	}

	private static Cargo cargoWith(List<ItemStack> initial) {
		Cargo cargo = new Cargo(initial.size());
		for (int slot = 0; slot < initial.size(); slot++) {
			cargo.inventory.setItem(slot, initial.get(slot).copy());
		}
		return cargo;
	}
}
