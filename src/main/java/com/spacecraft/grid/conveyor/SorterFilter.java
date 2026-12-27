package com.spacecraft.grid.conveyor;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.Set;
import net.minecraft.core.NonNullList;
import net.minecraft.world.ItemStackWithSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Filtre d'un trieur de convoyeurs : liste de {@value #SIZE} objets <em>fantômes</em> (un exemplaire, sans composants) et son sens,
 * comme dans Space Engineers. <b>Liste blanche</b> (défaut) : seuls passent les objets de la liste ; vide, rien ne passe. <b>Liste
 * noire</b> ({@link #blacklist}) : tout passe, sauf eux ; vide, tout passe. Changer de sens ne touche pas à la liste. L'objet seul compte
 * ({@code stack.is(item)} : composants ignorés). Les fantômes ne sont jamais des objets réels : on les copie depuis un objet tenu sans
 * le consommer, on les efface sans rien rendre. Sauvegarde sous {@value #KEY}, nettoyée à la relecture (un exemplaire, sans composants,
 * emplacements valides), et {@value #BLACKLIST_KEY} (absent, trieur d'avant : liste blanche).
 * Test d'appartenance par un ensemble d'objets comparés par référence, refait à chaque modification.
 */
public final class SorterFilter {
	/** Emplacements de la liste (deux rangées de neuf). */
	public static final int SIZE = 18;
	/** Clé de sauvegarde (liste d'objets avec leur emplacement). */
	public static final String KEY = "Filter";
	/** Clé de sauvegarde du sens de la liste (vrai : liste noire). */
	public static final String BLACKLIST_KEY = "blacklist";

	private final NonNullList<ItemStack> ghosts = NonNullList.withSize(SIZE, ItemStack.EMPTY);
	/** Objets des fantômes (par référence) : {@link #contains} sans parcourir la liste. */
	private final Set<Item> items = new ReferenceOpenHashSet<>();
	/** Liste noire : les objets de la liste sont bloqués, les autres passent. */
	private boolean blacklist;

	/** Fantôme d'un objet : un exemplaire du même objet, sans composants ; vide pour un objet vide. */
	public static ItemStack ghost(ItemStack stack) {
		return stack.isEmpty() ? ItemStack.EMPTY : new ItemStack(stack.getItem());
	}

	/** La pile passe-t-elle le filtre (objet seul, composants ignorés) ? Faux pour une pile vide. */
	public boolean matches(ItemStack stack) {
		return !stack.isEmpty() && allows(stack.getItem());
	}

	/** L'objet passe-t-il le filtre : dans la liste blanche, ou hors de la liste noire ? */
	public boolean allows(Item item) {
		return items.contains(item) != blacklist;
	}

	/** Rien ne peut passer : liste blanche vide. Une liste noire vide laisse tout passer. */
	public boolean blocksAll() {
		return !blacklist && items.isEmpty();
	}

	/** Liste noire (tout passe, sauf les objets de la liste) ; faux : liste blanche. */
	public boolean blacklist() {
		return blacklist;
	}

	/** Change le sens de la liste, sans toucher à ses objets ; vrai s'il a changé. */
	public boolean setBlacklist(boolean blacklist) {
		if (this.blacklist == blacklist) {
			return false;
		}
		this.blacklist = blacklist;
		return true;
	}

	/** Le filtre contient-il un fantôme de cet objet ? */
	public boolean contains(Item item) {
		return items.contains(item);
	}

	public boolean isEmpty() {
		return items.isEmpty();
	}

	/** Emplacements remplis. */
	public int count() {
		int count = 0;
		for (ItemStack ghost : ghosts) {
			if (!ghost.isEmpty()) {
				count++;
			}
		}
		return count;
	}

	/** Copie du fantôme de l'emplacement (vide hors bornes) : la modifier ne change pas le filtre. */
	public ItemStack get(int slot) {
		return slot >= 0 && slot < SIZE ? ghosts.get(slot).copy() : ItemStack.EMPTY;
	}

	/** Premier emplacement libre, ou -1 si le filtre est plein. */
	public int firstFree() {
		for (int slot = 0; slot < SIZE; slot++) {
			if (ghosts.get(slot).isEmpty()) {
				return slot;
			}
		}
		return -1;
	}

	/**
	 * Met dans l'emplacement le fantôme de {@code stack} (vide : efface) ; {@code stack} n'est ni consommé ni modifié. Vrai si
	 * l'emplacement a changé ; faux hors bornes.
	 */
	public boolean set(int slot, ItemStack stack) {
		if (slot < 0 || slot >= SIZE) {
			return false;
		}
		ItemStack ghost = ghost(stack);
		ItemStack current = ghosts.get(slot);
		if (current.isEmpty() ? ghost.isEmpty() : !ghost.isEmpty() && current.is(ghost.getItem())) {
			return false;
		}
		ghosts.set(slot, ghost);
		reindex();
		return true;
	}

	/** Ajoute l'objet au premier emplacement libre ; faux s'il y est déjà ou si le filtre est plein. */
	public boolean add(Item item) {
		int free = contains(item) ? -1 : firstFree();
		return free >= 0 && set(free, new ItemStack(item));
	}

	/** Retire l'objet de tous ses emplacements ; vrai s'il y était. */
	public boolean remove(Item item) {
		boolean changed = false;
		for (int slot = 0; slot < SIZE; slot++) {
			if (ghosts.get(slot).is(item)) {
				changed |= set(slot, ItemStack.EMPTY);
			}
		}
		return changed;
	}

	/** Vide la liste, sans changer son sens ; vrai si elle contenait quelque chose. */
	public boolean clear() {
		boolean changed = false;
		for (int slot = 0; slot < SIZE; slot++) {
			if (!ghosts.get(slot).isEmpty()) {
				ghosts.set(slot, ItemStack.EMPTY);
				changed = true;
			}
		}
		reindex();
		return changed;
	}

	public void save(ValueOutput output) {
		ValueOutput.TypedOutputList<ItemStackWithSlot> list = output.list(KEY, ItemStackWithSlot.CODEC);
		for (int slot = 0; slot < SIZE; slot++) {
			ItemStack ghost = ghosts.get(slot);
			if (!ghost.isEmpty()) {
				list.add(new ItemStackWithSlot(slot, ghost));
			}
		}
		output.putBoolean(BLACKLIST_KEY, blacklist);
	}

	/** Relit le filtre (l'ancien contenu est oublié) ; chaque entrée est ramenée à un fantôme, les emplacements invalides ignorés. */
	public void load(ValueInput input) {
		for (int slot = 0; slot < SIZE; slot++) {
			ghosts.set(slot, ItemStack.EMPTY);
		}
		for (ItemStackWithSlot entry : input.listOrEmpty(KEY, ItemStackWithSlot.CODEC)) {
			if (entry.isValidInContainer(SIZE)) {
				ghosts.set(entry.slot(), ghost(entry.stack()));
			}
		}
		blacklist = input.getBooleanOr(BLACKLIST_KEY, false);
		reindex();
	}

	private void reindex() {
		items.clear();
		for (ItemStack ghost : ghosts) {
			if (!ghost.isEmpty()) {
				items.add(ghost.getItem());
			}
		}
	}
}
