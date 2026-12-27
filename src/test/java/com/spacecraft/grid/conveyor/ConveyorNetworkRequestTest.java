package com.spacecraft.grid.conveyor;

import static com.spacecraft.grid.conveyor.ConveyorNetworkSinkTest.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.grid.conveyor.ConveyorNetworkSinkTest.Cargo;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Demande d'un objet à travers les trieurs ({@link ConveyorNetwork#request}) : de proche en proche et du plus près au plus loin, filtre de
 * chaque passage, quantité bornée, boucles, plafond des passages essayés, réseau du demandeur jamais sollicité.
 */
class ConveyorNetworkRequestTest {
	@BeforeAll
	static void bootstrap() {
		ConveyorNetworkSinkTest.bootstrap();
	}

	/** Passage de test entre deux réseaux, qui laisse passer {@code items}, dans les deux sens. */
	private static final class Gate implements ConveyorGate {
		private final Set<Item> items;
		private @Nullable ConveyorNetwork first;
		private @Nullable ConveyorNetwork second;
		private int asked;

		Gate(Item... items) {
			this.items = Set.of(items);
		}

		void between(ConveyorNetwork first, ConveyorNetwork second) {
			this.first = first;
			this.second = second;
		}

		@Override
		public @Nullable ConveyorNetwork across(ConveyorNetwork from, Item item) {
			asked++;
			return !items.contains(item) ? null : otherSide(from);
		}

		@Override
		public @Nullable ConveyorNetwork otherSide(ConveyorNetwork from) {
			return from == first ? second : from == second ? first : null;
		}
	}

	private static ConveyorNetwork network(List<Cargo> cargos, Gate... gates) {
		return new ConveyorNetwork(List.copyOf(cargos), List.of(), List.of(), List.of(gates));
	}

	private static Cargo cargo(Item item, int count) {
		Cargo cargo = new Cargo(2);
		cargo.inventory.setItem(0, new ItemStack(item, count));
		return cargo;
	}

	private static int request(ConveyorNetwork from, Item item, int max, Cargo target) {
		return from.request(item, stack -> true, max, target, target.inventory, 0, target.inventory.getContainerSize());
	}

	@Test
	void nearestFirstThenFurther() {
		Gate near = new Gate(Items.IRON_INGOT);
		Gate far = new Gate(Items.IRON_INGOT);
		Cargo middle = cargo(Items.IRON_INGOT, 3);
		Cargo end = cargo(Items.IRON_INGOT, 10);
		Cargo machine = new Cargo(3);
		ConveyorNetwork own = network(List.of(machine), near);
		ConveyorNetwork second = network(List.of(middle), near, far);
		ConveyorNetwork third = network(List.of(end), far);
		near.between(own, second);
		far.between(second, third);

		assertEquals(2, request(own, Items.IRON_INGOT, 2, machine), "assez au plus près");
		assertEquals(0, far.asked, "le suivant n'est pas essayé");
		assertEquals(5, request(own, Items.IRON_INGOT, 5, machine), "le reste plus loin");
		assertEquals(0, count(middle.inventory, Items.IRON_INGOT), "le plus près d'abord");
		assertEquals(6, count(end.inventory, Items.IRON_INGOT), "puis le plus loin");
		assertEquals(7, count(machine.inventory, Items.IRON_INGOT), "reçus par la machine");
		assertEquals(6, request(own, Items.IRON_INGOT, 50, machine), "tout ce qu'il reste");
		assertEquals(0, request(own, Items.IRON_INGOT, 50, machine), "plus rien");
		assertEquals(0, request(own, Items.IRON_INGOT, 0, machine), "rien demandé");
	}

	@Test
	void everyGateOnTheWayMustAcceptTheItem() {
		Gate near = new Gate(Items.IRON_INGOT);
		Gate far = new Gate(Items.IRON_INGOT, Items.GOLD_INGOT);
		Cargo middle = cargo(Items.GOLD_INGOT, 5);
		Cargo end = cargo(Items.GOLD_INGOT, 5);
		Cargo machine = new Cargo(3);
		ConveyorNetwork own = network(List.of(machine), near);
		ConveyorNetwork second = network(List.of(middle), near, far);
		near.between(own, second);
		far.between(second, network(List.of(end), far));
		assertEquals(0, request(own, Items.GOLD_INGOT, 5, machine), "l'or ne passe pas le premier trieur");
		assertEquals(10, count(middle.inventory, Items.GOLD_INGOT) + count(end.inventory, Items.GOLD_INGOT), "rien pris");
		assertEquals(0, new ConveyorNetwork(List.of(middle)).request(Items.GOLD_INGOT, stack -> true, 5, machine, machine.inventory, 0, 3),
			"réseau sans trieur");
	}

	@Test
	void loopsVisitEachNetworkOnceAndNeverTheRequester() {
		Gate a = new Gate(Items.IRON_INGOT);
		Gate b = new Gate(Items.IRON_INGOT);
		Gate c = new Gate(Items.IRON_INGOT);
		Cargo ownCargo = cargo(Items.IRON_INGOT, 5);
		Cargo secondCargo = cargo(Items.IRON_INGOT, 4);
		Cargo thirdCargo = cargo(Items.IRON_INGOT, 4);
		Cargo machine = new Cargo(3);
		ConveyorNetwork own = network(List.of(machine, ownCargo), a, c);
		ConveyorNetwork second = network(List.of(secondCargo), a, b);
		ConveyorNetwork third = network(List.of(thirdCargo), b, c);
		a.between(own, second);
		b.between(second, third);
		c.between(third, own);
		assertEquals(8, request(own, Items.IRON_INGOT, 64, machine), "les deux réseaux voisins, une fois chacun");
		assertEquals(5, count(ownCargo.inventory, Items.IRON_INGOT), "le réseau du demandeur se sert par pull, avant");
	}

	/** Cent trieurs d'autres objets autour de l'assembleur ne cachent pas celui du fer, relié en dernier. */
	@Test
	void sortersOfOtherItemsDoNotCount() {
		List<Gate> gates = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			gates.add(new Gate(Items.DIRT));
		}
		Gate last = new Gate(Items.IRON_INGOT);
		gates.add(last);
		Cargo machine = new Cargo(3);
		ConveyorNetwork own = network(List.of(machine), gates.toArray(Gate[]::new));
		for (Gate gate : gates) {
			gate.between(own, network(List.of(cargo(gate == last ? Items.IRON_INGOT : Items.DIRT, 5)), gate));
		}
		assertEquals(5, request(own, Items.IRON_INGOT, 5, machine), "fer trouvé derrière le dernier trieur");
	}

	@Test
	void requestIsBoundedOnAHugeBase() {
		int count = ConveyorNetwork.MAX_REQUEST_NETWORKS + 10;
		List<Gate> gates = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			gates.add(new Gate(Items.IRON_INGOT));
		}
		Cargo machine = new Cargo(3);
		ConveyorNetwork own = network(List.of(machine), gates.toArray(Gate[]::new));
		for (Gate gate : gates) {
			gate.between(own, network(List.of(cargo(Items.IRON_INGOT, 1)), gate));
		}
		assertEquals(ConveyorNetwork.MAX_REQUEST_NETWORKS, request(own, Items.IRON_INGOT, count, machine), "réseaux fouillés, un fer chacun");
	}

	@Test
	void combinedNetworksShareTheirGatesOnce() {
		Gate shared = new Gate(Items.IRON_INGOT);
		Gate other = new Gate(Items.IRON_INGOT);
		ConveyorNetwork combined = ConveyorNetwork.combine(List.of(List.of(network(List.of(new Cargo(1)), shared),
			network(List.of(new Cargo(1)), shared, other)))).getFirst();
		assertEquals(List.of(shared, other), combined.gates(), "sans doublon, dans l'ordre");
	}

	/** Réseaux physiquement reliés (panneau des conteneurs) : quel que soit le filtre, du plus près au plus loin, chacun une fois, borné. */
	@Test
	void linkedNetworksIgnoreFilters() {
		Gate a = new Gate();
		Gate b = new Gate(Items.DIRT);
		Gate c = new Gate();
		ConveyorNetwork own = network(List.of(new Cargo(1)), a, c);
		ConveyorNetwork second = network(List.of(new Cargo(1)), a, b);
		ConveyorNetwork third = network(List.of(new Cargo(1)), b, c);
		ConveyorNetwork alone = network(List.of(new Cargo(1)));
		a.between(own, second);
		b.between(second, third);
		c.between(third, own);
		assertEquals(List.of(own, second, third), own.linkedNetworks(), "boucle de trois réseaux");
		assertEquals(List.of(second, own, third), second.linkedNetworks(), "vue du deuxième");
		assertEquals(List.of(alone), alone.linkedNetworks(), "sans trieur");
		assertEquals(0, a.asked + b.asked + c.asked, "aucun objet demandé");

		List<Gate> gates = new ArrayList<>();
		for (int i = 0; i < ConveyorNetwork.MAX_REQUEST_NETWORKS + 10; i++) {
			gates.add(new Gate());
		}
		ConveyorNetwork hub = network(List.of(new Cargo(1)), gates.toArray(Gate[]::new));
		for (Gate gate : gates) {
			gate.between(hub, network(List.of(new Cargo(1)), gate));
		}
		assertEquals(ConveyorNetwork.MAX_REQUEST_NETWORKS + 1, hub.linkedNetworks().size(), "le réseau et ses voisins, au plus");
	}
}
