package com.spacecraft.content.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.world.SimpleContainer;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Répartition du butin et du contenu d'un bloc foré ({@link DrillHarvest#route}, {@link DrillHarvest#carriesContents}) : avec le
 * droit de fouiller, tout est collecté ; sans, le contenu va au sol, et la boîte de Shulker qui le porte avec lui. Une boîte vide
 * n'est pas un porteur. Vidage d'un conteneur ({@link DrillHarvest#empty}) : tout sort, même d'un inventaire qui se tasse.
 * Porteur : seul l'objet du bloc ({@link DrillHarvest#carried}). Annulation de la prise du contenu ({@link DrillHarvest#undo}) :
 * rien de perdu ni de doublé.
 */
class DrillHarvestTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		try {
			new ItemStack(Items.STONE);
		} catch (NullPointerException notBound) {
			// Composants des objets liés une seule fois par JVM (comme ConveyorComponentSourceTest).
			BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createLookup())
				.forEach(DataComponentInitializers.PendingComponents::apply);
		}
	}

	private static ItemStack shulkerWith(ItemStack... contents) {
		ItemStack box = new ItemStack(Items.SHULKER_BOX);
		box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(contents)));
		return box;
	}

	@Test
	void alliedChestContentsAreCollected() {
		ItemStack chest = new ItemStack(Items.CHEST);
		ItemStack iron = new ItemStack(Items.IRON_INGOT, 64);
		ItemStack gold = new ItemStack(Items.GOLD_INGOT, 10);
		DrillHarvest.Route route = DrillHarvest.route(List.of(chest), List.of(iron, gold), true);
		assertEquals(List.of(chest, iron, gold), route.collected(), "coffre et contenu collectés");
		assertTrue(route.grounded().isEmpty(), "rien au sol");
	}

	@Test
	void strangersChestContentsGoToTheGround() {
		ItemStack chest = new ItemStack(Items.CHEST);
		ItemStack iron = new ItemStack(Items.IRON_INGOT, 64);
		ItemStack gold = new ItemStack(Items.GOLD_INGOT, 10);
		DrillHarvest.Route route = DrillHarvest.route(List.of(chest), List.of(iron, gold), false);
		assertEquals(List.of(chest), route.collected(), "le coffre est collecté (casser oui)");
		assertEquals(List.of(iron, gold), route.grounded(), "le contenu au sol (fouiller non)");
	}

	@Test
	void shulkerBoxCarriesItsContents() {
		ItemStack box = shulkerWith(new ItemStack(Items.DIAMOND, 5), ItemStack.EMPTY, new ItemStack(Items.EMERALD, 3));
		assertTrue(DrillHarvest.carriesContents(box), "boîte garnie : porteur");
		DrillHarvest.Route route = DrillHarvest.route(List.of(box), List.of(), true);
		assertEquals(1, route.collected().size());
		assertSame(box, route.collected().getFirst(), "la boîte avec son contenu, collectée");
		assertTrue(route.grounded().isEmpty());
	}

	@Test
	void strangersShulkerBoxGoesToTheGround() {
		ItemStack box = shulkerWith(new ItemStack(Items.DIAMOND, 5));
		ItemStack other = new ItemStack(Items.COBBLESTONE);
		DrillHarvest.Route route = DrillHarvest.route(List.of(box, other), List.of(), false);
		assertEquals(List.of(other), route.collected(), "le butin sans contenu reste collecté");
		assertEquals(List.of(box), route.grounded(), "la boîte qui porte le contenu d'un autre, au sol");
	}

	@Test
	void emptyShulkerBoxIsNotACarrier() {
		ItemStack plain = new ItemStack(Items.SHULKER_BOX);
		ItemStack emptied = shulkerWith();
		ItemStack bundle = new ItemStack(Items.BUNDLE);
		assertFalse(DrillHarvest.carriesContents(plain), "boîte sans composant");
		assertFalse(DrillHarvest.carriesContents(emptied), "boîte au contenu vide");
		assertFalse(DrillHarvest.carriesContents(bundle), "sac vide");
		DrillHarvest.Route route = DrillHarvest.route(List.of(emptied), List.of(), false);
		assertEquals(List.of(emptied), route.collected(), "une boîte vide d'un autre est collectée comme un bloc");
		assertTrue(route.grounded().isEmpty());
	}

	/** Inventaire qui se tasse : un emplacement retiré, les suivants avancent d'un cran (comme une liste). */
	private static final class CompactingContainer extends SimpleContainer {
		CompactingContainer(ItemStack... stacks) {
			super(stacks.length);
			for (int slot = 0; slot < stacks.length; slot++) {
				setItem(slot, stacks[slot]);
			}
		}

		@Override
		public ItemStack removeItemNoUpdate(int slot) {
			ItemStack removed = getItem(slot);
			for (int next = slot; next < getContainerSize() - 1; next++) {
				setItem(next, getItem(next + 1));
			}
			setItem(getContainerSize() - 1, ItemStack.EMPTY);
			return removed;
		}
	}

	@Test
	void emptyTakesEverythingFromACompactingContainer() {
		CompactingContainer container = new CompactingContainer(new ItemStack(Items.DIAMOND, 5), new ItemStack(Items.EMERALD, 3),
			new ItemStack(Items.GOLD_INGOT, 7), new ItemStack(Items.IRON_INGOT, 2), new ItemStack(Items.APPLE, 4));
		List<ItemStack> taken = DrillHarvest.empty(container);
		assertTrue(container.isEmpty(), "piles laissées dans le conteneur : " + container);
		assertEquals(5, taken.size(), "piles retirées : " + taken);
		assertEquals(5 + 3 + 7 + 2 + 4, taken.stream().mapToInt(ItemStack::getCount).sum(), "objets retirés");
	}

	@Test
	void emptyTakesEverythingFromAPlainContainer() {
		SimpleContainer container = new SimpleContainer(27);
		container.setItem(0, new ItemStack(Items.DIAMOND, 5));
		container.setItem(13, new ItemStack(Items.EMERALD, 3));
		container.setItem(26, new ItemStack(Items.GOLD_INGOT, 7));
		List<ItemStack> taken = DrillHarvest.empty(container);
		assertTrue(container.isEmpty(), "piles laissées dans le conteneur");
		assertEquals(List.of(Items.DIAMOND, Items.EMERALD, Items.GOLD_INGOT), taken.stream().map(ItemStack::getItem).toList(), "ordre des emplacements");
	}

	/**
	 * Porteur du contenu (revue M-e) : seul l'objet du bloc lui-même compte ; un objet garni sans rapport avec l'inventaire (un sac
	 * plein ajouté par une table de butin) ne fait pas passer le contenu réel pour porté.
	 */
	@Test
	void onlyTheBlocksOwnItemCarriesItsContents() {
		ItemStack filledBundle = new ItemStack(Items.BUNDLE);
		filledBundle.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(new ItemStackTemplate(Items.DIAMOND, 2))));
		BlockState chest = Blocks.CHEST.defaultBlockState();
		assertFalse(DrillHarvest.carried(chest, List.of(new ItemStack(Items.CHEST), filledBundle)), "sac plein sans rapport avec le coffre");
		assertFalse(DrillHarvest.carried(chest, List.of(new ItemStack(Items.CHEST))), "coffre seul");
		ItemStack filledChest = new ItemStack(Items.CHEST);
		filledChest.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.IRON_INGOT, 3))));
		assertTrue(DrillHarvest.carried(chest, List.of(filledChest)), "coffre qui recopie son inventaire (paquet de données)");
		assertTrue(DrillHarvest.carried(Blocks.SHULKER_BOX.defaultBlockState(), List.of(shulkerWith(new ItemStack(Items.EMERALD)))), "boîte de Shulker");
		assertFalse(DrillHarvest.carried(Blocks.SHULKER_BOX.defaultBlockState(), List.of(new ItemStack(Items.SHULKER_BOX))), "boîte vide");
	}

	/** Prise du contenu d'un porteur annulée (revue M1) : la boîte retrouve ses emplacements, rien n'est livré à part. */
	@Test
	void undoRestoresACarrier() {
		ShulkerBoxBlockEntity box = new ShulkerBoxBlockEntity(BlockPos.ZERO, Blocks.SHULKER_BOX.defaultBlockState());
		box.setItem(2, new ItemStack(Items.DIAMOND, 5));
		box.setItem(7, new ItemStack(Items.EMERALD, 3));
		DrillHarvest.Plan plan = new DrillHarvest.Plan(BlockPos.ZERO, box.getBlockState(), box, ItemStack.EMPTY,
			List.of(shulkerWith(new ItemStack(Items.DIAMOND, 5), new ItemStack(Items.EMERALD, 3))), List.of(), DrillHarvest.Kind.CARRIED);
		DrillHarvest.Taken taken = DrillHarvest.take(plan);
		assertTrue(box.isEmpty(), "boîte vidée avant le retrait");
		assertTrue(taken.loose().isEmpty(), "rien à livrer à part");
		List<ItemStack> rest = DrillHarvest.undo(plan, taken);
		assertTrue(rest.isEmpty(), "rien à livrer après l'annulation : " + rest);
		assertEquals(5, box.getItem(2).getCount(), "diamants remis à leur place");
		assertTrue(box.getItem(7).is(Items.EMERALD) && box.getItem(7).getCount() == 3, "émeraudes remises à leur place");
	}

	/** Porteur disparu entre-temps : ses emplacements sont livrés, rien n'est perdu. */
	@Test
	void undoOfARemovedCarrierDeliversItsSlots() {
		ShulkerBoxBlockEntity box = new ShulkerBoxBlockEntity(BlockPos.ZERO, Blocks.SHULKER_BOX.defaultBlockState());
		box.setItem(0, new ItemStack(Items.GOLD_INGOT, 4));
		DrillHarvest.Plan plan = new DrillHarvest.Plan(BlockPos.ZERO, box.getBlockState(), box, ItemStack.EMPTY,
			List.of(shulkerWith(new ItemStack(Items.GOLD_INGOT, 4))), List.of(), DrillHarvest.Kind.CARRIED);
		DrillHarvest.Taken taken = DrillHarvest.take(plan);
		box.setRemoved();
		List<ItemStack> rest = DrillHarvest.undo(plan, taken);
		assertEquals(1, rest.size(), "emplacements livrés : " + rest);
		assertTrue(rest.get(0).is(Items.GOLD_INGOT) && rest.get(0).getCount() == 4);
	}

	/** Contenu d'un coffre retiré puis retrait annulé : il est rendu, à livrer sans le butin. */
	@Test
	void undoDeliversTakenContents() {
		ChestBlockEntity chest = new ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState());
		chest.setItem(4, new ItemStack(Items.IRON_INGOT, 3));
		DrillHarvest.Plan plan = new DrillHarvest.Plan(BlockPos.ZERO, chest.getBlockState(), chest, ItemStack.EMPTY,
			List.of(new ItemStack(Items.CHEST)), List.of(new ItemStack(Items.IRON_INGOT, 3)), DrillHarvest.Kind.EMPTIED);
		DrillHarvest.Taken taken = DrillHarvest.take(plan);
		assertTrue(chest.isEmpty(), "coffre vidé");
		List<ItemStack> rest = DrillHarvest.undo(plan, taken);
		assertEquals(1, rest.size(), "contenu rendu : " + rest);
		assertTrue(rest.get(0).is(Items.IRON_INGOT) && rest.get(0).getCount() == 3);
	}
}
