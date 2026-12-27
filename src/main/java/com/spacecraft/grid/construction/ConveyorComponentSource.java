package com.spacecraft.grid.construction;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.conveyor.ItemTransfer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Réseau de convoyeurs comme source de composants d'un outil de vaisseau (P9_DESIGN §7.1, D10), à travers le tampon
 * interne du bloc ({@code buffer}, 9 emplacements sauvegardés avec lui) :
 * <ul>
 *   <li>{@link #tryTake} consomme le tampon, sinon tire une unité du réseau dans le tampon ({@link ConveyorNetwork#pull},
 *       filtre = l'objet demandé) et la consomme ;</li>
 *   <li>{@link #canAccept} simule exactement le rangement des unités déjà réservées plus celle-ci : d'abord le réseau
 *       ({@link ConveyorNetwork#simulatePush}), le reste dans le tampon ;</li>
 *   <li>{@link #commit} pousse les unités réservées dans le réseau, et garde le reste dans le tampon. Tampon plein :
 *       {@code canAccept} répond non et l'outil s'arrête ; rien n'est jamais lâché au sol.</li>
 * </ul>
 * Collecteur ({@link ItemSink}) du contenu d'un conteneur meulé, selon la même règle (réseau, puis tampon). {@link #flush}
 * vide le tampon dans le réseau dès qu'il y a de la place. Sans réseau (outil relié à aucun convoyeur), seul le tampon
 * sert. Instance d'un tick : à refaire à chaque utilisation (le réseau change avec la grille).
 */
public final class ConveyorComponentSource implements ComponentSource, ItemSink {
	private final Container buffer;
	private final @Nullable ConveyorNetwork network;
	private final Consumer<ItemStack> overflow;
	private final List<ItemStack> pending = new ArrayList<>();

	/**
	 * @param overflow reçoit ce qui n'entrerait ni dans le réseau ni dans le tampon au {@link #commit} ; n'arrive pas si
	 *                 {@link #canAccept} a été consulté (simulation exacte), filet de sécurité contre une perte
	 */
	public ConveyorComponentSource(Container buffer, @Nullable ConveyorNetwork network, Consumer<ItemStack> overflow) {
		this.buffer = buffer;
		this.network = network;
		this.overflow = overflow;
	}

	public @Nullable ConveyorNetwork network() {
		return network;
	}

	/**
	 * Acteur des échanges avec le réseau : le bloc de l'outil (son tampon), dont le propriétaire décide des cargos avec lesquels
	 * il échange (docs/OWNERSHIP.md : alliés seulement) ; null pour un tampon qui n'est pas un bloc (tests).
	 */
	private @Nullable SEBlockEntity actor() {
		return buffer instanceof SEBlockEntity blockEntity ? blockEntity : null;
	}

	@Override
	public boolean tryTake(Item item) {
		if (takeFromBuffer(item)) {
			return true;
		}
		return network != null && network.pull(stack -> stack.is(item), 1, null, buffer, 0, buffer.getContainerSize()) > 0 && takeFromBuffer(item);
	}

	private boolean takeFromBuffer(Item item) {
		for (int slot = 0; slot < buffer.getContainerSize(); slot++) {
			if (buffer.getItem(slot).is(item)) {
				buffer.removeItem(slot, 1);
				return true;
			}
		}
		return false;
	}

	@Override
	public boolean canAccept(Item item) {
		List<ItemStack> wanted = new ArrayList<>(pending.size() + 1);
		for (ItemStack stack : pending) {
			wanted.add(stack.copy());
		}
		wanted.add(new ItemStack(item));
		return fits(wanted);
	}

	/**
	 * Les piles entreraient-elles en entier, après les unités déjà réservées, dans le réseau puis le tampon ? Simulation
	 * exacte, sans rien modifier (piles déjà présentes, emplacements vides, limites de pile).
	 */
	public boolean fitsAfterPending(List<ItemStack> stacks) {
		List<ItemStack> wanted = new ArrayList<>(pending.size() + stacks.size());
		for (ItemStack stack : pending) {
			wanted.add(stack.copy());
		}
		for (ItemStack stack : stacks) {
			wanted.add(stack.copy());
		}
		return fits(wanted);
	}

	private boolean fits(List<ItemStack> wanted) {
		List<ItemStack> rests = network != null ? network.simulatePush(wanted, null, actor()) : wanted;
		List<ItemStack> simulated = new ArrayList<>(buffer.getContainerSize());
		for (int slot = 0; slot < buffer.getContainerSize(); slot++) {
			simulated.add(buffer.getItem(slot).copy());
		}
		for (ItemStack rest : rests) {
			if (!rest.isEmpty() && !insertSimulated(simulated, rest.copy())) {
				return false;
			}
		}
		return true;
	}

	/** Insertion simulée dans une copie du tampon, comme {@link ItemTransfer#insert} (piles existantes, puis vides). */
	private boolean insertSimulated(List<ItemStack> slots, ItemStack stack) {
		int limit = buffer.getMaxStackSize(stack);
		for (ItemStack slot : slots) {
			if (stack.isEmpty()) {
				return true;
			}
			if (!slot.isEmpty() && ItemStack.isSameItemSameComponents(slot, stack)) {
				int moved = Math.min(stack.getCount(), Math.min(limit, slot.getMaxStackSize()) - slot.getCount());
				if (moved > 0) {
					slot.grow(moved);
					stack.shrink(moved);
				}
			}
		}
		for (int i = 0; i < slots.size() && !stack.isEmpty(); i++) {
			if (slots.get(i).isEmpty()) {
				int moved = Math.min(stack.getCount(), limit);
				slots.set(i, stack.copyWithCount(moved));
				stack.shrink(moved);
			}
		}
		return stack.isEmpty();
	}

	@Override
	public void reserve(Item item) {
		for (ItemStack stack : pending) {
			if (stack.is(item) && stack.getCount() < stack.getMaxStackSize()) {
				stack.grow(1);
				return;
			}
		}
		pending.add(new ItemStack(item));
	}

	@Override
	public void commit() {
		for (ItemStack stack : pending) {
			store(stack);
		}
		pending.clear();
	}

	/**
	 * Range une pile dont la place a été vérifiée (réseau, puis tampon) ; ce qui n'entrerait nulle part passe au filet de
	 * sécurité du constructeur (journalisé) : jamais perdu.
	 */
	public void store(ItemStack stack) {
		ItemStack rest = accept(stack);
		if (!rest.isEmpty()) {
			SpaceCraft.LOGGER.warn("Outil de vaisseau : {} sans place malgré la vérification, rendu par le filet de sécurité", rest);
			overflow.accept(rest);
		}
	}

	/** Réseau d'abord, puis tampon ; renvoie ce qui n'entre nulle part. */
	@Override
	public ItemStack accept(ItemStack stack) {
		ItemStack rest = network != null ? network.push(stack, null, actor()) : stack.copy();
		if (rest.isEmpty()) {
			return ItemStack.EMPTY;
		}
		return ItemTransfer.insert(buffer, 0, buffer.getContainerSize(), rest, false);
	}

	/** Comme {@link #accept} pour chaque pile, mais le réseau n'est parcouru qu'une fois ({@link ConveyorNetwork#pushAll}). */
	@Override
	public List<ItemStack> acceptAll(List<ItemStack> stacks, boolean whole) {
		List<ItemStack> rests = new ArrayList<>();
		for (ItemStack refused : network != null ? network.pushAll(stacks, null, actor()) : stacks) {
			ItemStack rest = refused.isEmpty() ? ItemStack.EMPTY : ItemTransfer.insert(buffer, 0, buffer.getContainerSize(), refused, false);
			if (!rest.isEmpty()) {
				rests.add(rest);
			}
		}
		return rests;
	}

	/** Vide le tampon dans le réseau autant que possible ; vrai si le tampon est vide ensuite. */
	public boolean flush() {
		boolean empty = true;
		for (int slot = 0; slot < buffer.getContainerSize(); slot++) {
			ItemStack stack = buffer.getItem(slot);
			if (stack.isEmpty()) {
				continue;
			}
			if (network != null) {
				ItemStack rest = network.push(stack, null, actor());
				if (rest.getCount() != stack.getCount()) {
					buffer.setItem(slot, rest);
				}
				empty &= rest.isEmpty();
			} else {
				empty = false;
			}
		}
		return empty;
	}

	@Override
	public boolean infinite() {
		return false;
	}

	@Override
	public boolean receivesItems() {
		return true;
	}
}
