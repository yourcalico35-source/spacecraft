package com.spacecraft.ship.interact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Récupération partielle du butin d'un bloc de bord écrasé (revue du chantier vanilla-armor, M3) : une pile qui porte un contenu
 * (composant {@code container} ou {@code bundle_contents} non vide) est traitée comme une boîte de Shulker, jamais réduite avec
 * son contenu.
 */
class HeldContentsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		// Les composants des objets (taille de pile…) ne sont liés qu'au chargement des registres d'un monde.
		BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createLookup())
			.forEach(DataComponentInitializers.PendingComponents::apply);
	}

	private static List<ItemStack> salvage(ItemStack drop, double ratio) {
		List<ItemStack> out = new ArrayList<>();
		HeldContents.salvage(drop, ratio, RandomSource.create(42L), out::add);
		return out;
	}

	private static int count(List<ItemStack> stacks, net.minecraft.world.item.Item item) {
		return stacks.stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
	}

	private static ItemStack crate() {
		ItemStack crate = new ItemStack(Items.BARREL);
		crate.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.DIAMOND, 5),
			new ItemStack(Items.IRON_INGOT, 3))));
		return crate;
	}

	/** Objet perdu (tirage au-delà du ratio) : son contenu est rendu en entier, l'objet seul est perdu. */
	@Test
	void lostCarrierReturnsItsContents() {
		List<ItemStack> out = salvage(crate(), 0.0);
		assertEquals(5, count(out, Items.DIAMOND));
		assertEquals(3, count(out, Items.IRON_INGOT));
		assertEquals(0, count(out, Items.BARREL), "objet porteur perdu");

		ItemStack bundle = new ItemStack(Items.BUNDLE);
		bundle.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(new ItemStackTemplate(Items.ARROW, 7))));
		List<ItemStack> fromBundle = salvage(bundle, 0.0);
		assertEquals(7, count(fromBundle, Items.ARROW));
		assertEquals(0, count(fromBundle, Items.BUNDLE));
	}

	/** Objet gardé (tirage sous le ratio) : il tombe entier, contenu compris, sans rien en double. */
	@Test
	void keptCarrierDropsWhole() {
		List<ItemStack> out = salvage(crate(), 1.0);
		assertEquals(1, out.size());
		ItemStack kept = out.getFirst();
		assertTrue(kept.is(Items.BARREL));
		assertEquals(1, kept.getCount());
		assertEquals(5, count(kept.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).nonEmptyItemCopyStream().toList(),
			Items.DIAMOND));
	}

	/** Pile sans contenu (composant vide compris) : réduite au ratio, comme avant. */
	@Test
	void plainStacksAreRounded() {
		assertTrue(salvage(new ItemStack(Items.COBBLESTONE, 10), 0.0).isEmpty());
		assertEquals(10, count(salvage(new ItemStack(Items.COBBLESTONE, 10), 1.0), Items.COBBLESTONE));
		ItemStack empty = new ItemStack(Items.BARREL);
		empty.set(DataComponents.CONTAINER, ItemContainerContents.EMPTY);
		assertTrue(salvage(empty, 0.0).isEmpty(), "contenu vide : pile ordinaire");
		ItemStack emptyBundle = new ItemStack(Items.BUNDLE);
		assertTrue(salvage(emptyBundle, 0.0).isEmpty(), "sac vide : pile ordinaire");
		int total = 0;
		RandomSource random = RandomSource.create(7L);
		for (int i = 0; i < 1_000; i++) {
			List<ItemStack> out = new ArrayList<>();
			HeldContents.salvage(new ItemStack(Items.COBBLESTONE, 10), 0.3, random, out::add);
			total += count(out, Items.COBBLESTONE);
		}
		assertEquals(3_000, total, 150, "moyenne au ratio");
	}
}
