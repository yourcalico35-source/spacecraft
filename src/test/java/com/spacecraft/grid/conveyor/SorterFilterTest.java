package com.spacecraft.grid.conveyor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.ItemStackWithSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueOutput;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Filtre du trieur de convoyeurs : liste blanche de {@value SorterFilter#SIZE} objets fantômes (un exemplaire, sans composants),
 * comparés par objet seul ; filtre vide : rien ne passe ; sauvegarde nettoyée à la relecture.
 */
class SorterFilterTest {
	@BeforeAll
	static void bootstrap() {
		ConveyorNetworkSinkTest.bootstrap();
	}

	@Test
	void emptyFilterMatchesNothing() {
		SorterFilter filter = new SorterFilter();
		assertTrue(filter.isEmpty(), "filtre neuf vide");
		assertEquals(0, filter.count(), "aucun emplacement rempli");
		assertFalse(filter.matches(new ItemStack(Items.COBBLESTONE)), "filtre vide : la pierre ne passe pas");
		assertFalse(filter.matches(ItemStack.EMPTY), "rien ne correspond au vide");
		assertEquals(0, filter.firstFree(), "premier emplacement libre : 0");
	}

	@Test
	void matchesByItemIgnoringComponents() {
		SorterFilter filter = new SorterFilter();
		assertTrue(filter.set(4, new ItemStack(Items.DIAMOND_SWORD)), "épée posée");
		ItemStack named = new ItemStack(Items.DIAMOND_SWORD);
		named.set(DataComponents.CUSTOM_NAME, Component.literal("Excalibur"));
		named.setDamageValue(17);
		assertTrue(filter.matches(named), "même objet, composants différents : passe");
		assertFalse(filter.matches(new ItemStack(Items.IRON_SWORD)), "autre objet : ne passe pas");
		assertFalse(filter.matches(ItemStack.EMPTY), "vide");
		assertEquals(1, filter.count(), "un emplacement rempli");
		assertTrue(filter.contains(Items.DIAMOND_SWORD) && !filter.contains(Items.IRON_SWORD), "contenu");
		assertEquals(0, filter.firstFree(), "premier libre : 0");
		assertTrue(filter.set(4, ItemStack.EMPTY), "emplacement vidé");
		assertFalse(filter.set(4, ItemStack.EMPTY), "déjà vide : inchangé");
		assertTrue(filter.isEmpty(), "de nouveau vide");
	}

	@Test
	void ghostIsSingleWithoutComponents() {
		SorterFilter filter = new SorterFilter();
		ItemStack named = new ItemStack(Items.COBBLESTONE, 64);
		named.set(DataComponents.CUSTOM_NAME, Component.literal("Pierre précieuse"));
		filter.set(0, named);
		ItemStack ghost = filter.get(0);
		assertEquals(1, ghost.getCount(), "un seul exemplaire");
		assertTrue(ghost.is(Items.COBBLESTONE), "même objet");
		assertTrue(ghost.getComponentsPatch().isEmpty(), "sans composants : " + ghost.getComponentsPatch());
		assertEquals(64, named.getCount(), "l'objet d'origine n'est pas consommé");
		assertFalse(filter.set(0, new ItemStack(Items.COBBLESTONE, 3)), "même fantôme : inchangé");
		ghost.setCount(40);
		assertEquals(1, filter.get(0).getCount(), "la copie rendue ne modifie pas le filtre");
		assertTrue(filter.set(3, new ItemStack(Items.COBBLESTONE)) && filter.count() == 2, "doublon permis");
		assertFalse(filter.set(-1, new ItemStack(Items.DIRT)) || filter.set(SorterFilter.SIZE, new ItemStack(Items.DIRT)), "hors bornes refusé");
		assertTrue(filter.clear(), "filtre vidé");
		assertFalse(filter.clear(), "déjà vide");
	}

	@Test
	void addAndRemoveByItem() {
		SorterFilter filter = new SorterFilter();
		assertTrue(filter.add(Items.IRON_INGOT), "ajouté");
		assertFalse(filter.add(Items.IRON_INGOT), "déjà là");
		filter.set(5, new ItemStack(Items.IRON_INGOT));
		assertTrue(filter.add(Items.DIRT) && filter.get(1).is(Items.DIRT), "premier emplacement libre");
		assertTrue(filter.remove(Items.IRON_INGOT), "retiré de tous ses emplacements");
		assertFalse(filter.contains(Items.IRON_INGOT) || filter.remove(Items.IRON_INGOT), "plus là");
		assertEquals(1, filter.count(), "le reste ne bouge pas");
		for (int slot = 0; slot < SorterFilter.SIZE; slot++) {
			filter.set(slot, new ItemStack(Items.COBBLESTONE));
		}
		assertFalse(filter.add(Items.IRON_INGOT), "filtre plein");
	}

	@Test
	void saveLoadRoundTripSanitizes() {
		SorterFilter filter = new SorterFilter();
		filter.set(0, new ItemStack(Items.COBBLESTONE));
		filter.set(17, new ItemStack(Items.RAW_IRON));
		TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
		filter.save(output);
		CompoundTag saved = output.buildResult();
		assertTrue(saved.contains(SorterFilter.KEY), "clé du filtre : " + saved);
		SorterFilter reloaded = new SorterFilter();
		reloaded.load(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, saved));
		assertTrue(reloaded.get(0).is(Items.COBBLESTONE) && reloaded.get(17).is(Items.RAW_IRON) && reloaded.count() == 2, "relu");

		// NBT trafiqué : pile de 5 nommée, emplacement hors bornes, puis relecture d'un filtre déjà rempli.
		TagValueOutput forged = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
		ValueOutput.TypedOutputList<ItemStackWithSlot> list = forged.list(SorterFilter.KEY, ItemStackWithSlot.CODEC);
		ItemStack named = new ItemStack(Items.DIAMOND, 5);
		named.set(DataComponents.CUSTOM_NAME, Component.literal("Faux"));
		list.add(new ItemStackWithSlot(2, named));
		list.add(new ItemStackWithSlot(SorterFilter.SIZE + 3, new ItemStack(Items.EMERALD)));
		reloaded.load(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, forged.buildResult()));
		assertEquals(1, reloaded.count(), "seul l'emplacement valide reste, l'ancien contenu est oublié");
		ItemStack ghost = reloaded.get(2);
		assertTrue(ghost.is(Items.DIAMOND) && ghost.getCount() == 1 && ghost.getComponentsPatch().isEmpty(), "nettoyé : " + ghost);
		reloaded.load(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, new CompoundTag()));
		assertTrue(reloaded.isEmpty(), "absence de clé : filtre vide");
	}
}
