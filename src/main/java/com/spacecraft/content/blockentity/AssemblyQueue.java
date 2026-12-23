package com.spacecraft.content.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.content.menu.MachineMenu;
import com.spacecraft.content.recipe.AssemblingRecipe;
import com.spacecraft.content.recipe.IngredientAllocation;
import com.spacecraft.content.recipe.MachineRecipes;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.conveyor.ItemTransfer;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.recipe.v1.sync.SynchronizedRecipes;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.ExtraCodecs;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * File d'attente d'assemblage : le joueur choisit des composants et des quantités ; la machine
 * tire les ingrédients manquants du réseau de convoyeurs, puis des réseaux voisins à travers les trieurs
 * qui laissent passer les demandes ({@link ConveyorNetwork#request}) (ou les prend dans ses emplacements
 * d'entrée), fabrique l'élément en tête puis passe au suivant.
 *
 * <p>Les entrées utiles à un élément de la file, de la tête à la fin, restent dans la machine ; les autres
 * (toutes si la file est vide) repartent ({@link #releases}) : poussées vers les cargos de son réseau, ou, s'il n'y
 * en a pas, prises par un trieur voisin comme dans un cargo. Écran ouvert, rien ne repart : le joueur est en train
 * de remplir la machine. Seule la place manquante pour la tête fait partir, dans les deux cas, ce dont la tête n'a
 * pas besoin.
 */
final class AssemblyQueue {
	static final int MAX_COUNT = 999;
	/**
	 * Attente (ticks) avant de redemander à travers les trieurs quand aucun n'a rien donné : ce parcours lit tous les cargos voisins,
	 * et l'ingrédient n'existe peut-être nulle part. Le réseau de la machine, lui, est relu à chaque tour.
	 */
	static final int REQUEST_RETRY = 4 * BlockDefinitions.CONVEYOR_INTERVAL;

	private final List<Entry> entries = new ArrayList<>();
	private final int inputFrom;
	private final int inputTo;
	private final int outputFrom;
	private final int outputTo;
	private final double speed;
	private final boolean basicOnly;
	private double progress;
	private int duration;
	private MachineStatus status = MachineStatus.IDLE;
	/** La tête attend un ingrédient qui n'a plus de place dans les entrées (jugé à chaque tour de convoyeur). */
	private boolean starved;
	/** Pas de demande à travers les trieurs avant ce tick ({@link #REQUEST_RETRY}). */
	private long nextRequest = Long.MIN_VALUE;
	// Recette de tête et son produit, gardés tant que ni la tête ni les recettes ne changent.
	private @Nullable SynchronizedRecipes cachedSource;
	private @Nullable ResourceKey<Recipe<?>> cachedKey;
	private @Nullable RecipeHolder<AssemblingRecipe> cachedHolder;
	private ItemStack cachedProduct = ItemStack.EMPTY;

	AssemblyQueue(int inputFrom, int inputTo, int outputFrom, int outputTo, double speed, boolean basicOnly) {
		this.inputFrom = inputFrom;
		this.inputTo = inputTo;
		this.outputFrom = outputFrom;
		this.outputTo = outputTo;
		this.speed = speed;
		this.basicOnly = basicOnly;
	}

	List<Entry> entries() {
		return entries;
	}

	/** Ajoute {@code count} exemplaires ; fusionne avec la dernière entrée si c'est la même recette. */
	boolean add(ResourceKey<Recipe<?>> recipe, int count) {
		if (count <= 0) {
			return false;
		}
		if (!entries.isEmpty()) {
			Entry last = entries.getLast();
			if (last.recipe().equals(recipe)) {
				entries.set(entries.size() - 1, new Entry(recipe, Math.min(MAX_COUNT, last.count() + count)));
				return true;
			}
		}
		if (entries.size() >= MachineMenu.QUEUE_SLOTS) {
			return false;
		}
		entries.add(new Entry(recipe, Math.min(MAX_COUNT, count)));
		return true;
	}

	/**
	 * Commande (bouton, minuterie, programme) : {@code count} exemplaires de plus, ajoutés aux entrées de la même recette où qu'elles
	 * soient dans la file (des commandes alternées ne la remplissent pas), puis en fin de file, {@value #MAX_COUNT} par entrée. Ce qui
	 * n'a plus de place est abandonné.
	 *
	 * @return vrai si au moins un exemplaire est commandé
	 */
	boolean order(ResourceKey<Recipe<?>> recipe, int count) {
		int left = count;
		for (int i = 0; i < entries.size() && left > 0; i++) {
			Entry entry = entries.get(i);
			if (entry.recipe().equals(recipe) && entry.count() < MAX_COUNT) {
				int added = Math.min(left, MAX_COUNT - entry.count());
				entries.set(i, new Entry(recipe, entry.count() + added));
				left -= added;
			}
		}
		while (left > 0 && entries.size() < MachineMenu.QUEUE_SLOTS) {
			int added = Math.min(left, MAX_COUNT);
			entries.add(new Entry(recipe, added));
			left -= added;
		}
		return left < count;
	}

	/** Une commande de cette recette serait-elle acceptée ({@link #order}) ? */
	boolean accepts(ResourceKey<Recipe<?>> recipe) {
		return entries.size() < MachineMenu.QUEUE_SLOTS
			|| entries.stream().anyMatch(entry -> entry.recipe().equals(recipe) && entry.count() < MAX_COUNT);
	}

	/** Vide la file ; vrai si elle contenait quelque chose. */
	boolean clear() {
		if (entries.isEmpty()) {
			return false;
		}
		entries.clear();
		progress = 0;
		starved = false;
		return true;
	}

	/** Retire {@code count} exemplaires de l'entrée {@code index} (toute l'entrée si count ≥ quantité). */
	boolean remove(int index, int count) {
		if (index < 0 || index >= entries.size()) {
			return false;
		}
		Entry entry = entries.get(index);
		if (count >= entry.count()) {
			entries.remove(index);
			if (index == 0) {
				progress = 0;
				starved = false;
			}
		} else {
			entries.set(index, new Entry(entry.recipe(), entry.count() - count));
		}
		return true;
	}

	/**
	 * Avance d'un tick.
	 *
	 * @param network réseau de convoyeurs à solliciter ce tick (null : pas d'échange)
	 * @param viewed un joueur a l'écran de la machine ouvert : ses entrées ne repartent pas
	 * @return vrai si la machine a de quoi fabriquer (et doit donc demander de l'énergie)
	 */
	boolean tick(Container container, ConveyorEndpoint self, Level level, double power, @Nullable ConveyorNetwork network,
		boolean viewed) {
		if (entries.isEmpty()) {
			starved = false;
			if (network != null) {
				returnInputs(container, self, level, network, viewed);
			}
			progress = 0;
			status = MachineStatus.IDLE;
			return false;
		}
		RecipeHolder<AssemblingRecipe> holder = headRecipe(level, entries.getFirst().recipe());
		if (holder == null || (basicOnly && !holder.value().basic())) {
			// Recette disparue (datapack) ou interdite sur cette machine : on l'écarte.
			entries.removeFirst();
			progress = 0;
			starved = false;
			status = MachineStatus.IDLE;
			return false;
		}
		AssemblingRecipe recipe = holder.value();
		List<AssemblingRecipe.CountedIngredient> ingredients = recipe.ingredients();
		duration = recipe.time();

		if (network != null) {
			IngredientAllocation allocation = IngredientAllocation.of(container, inputFrom, inputTo, ingredients);
			starved = starved(container, ingredients, allocation);
			returnInputs(container, self, level, network, viewed);
			if (starved) {
				// Rendues aux cargos de la machine, les entrées en trop ont déjà fait de la place ; sinon un trieur les prendra.
				allocation = IngredientAllocation.of(container, inputFrom, inputTo, ingredients);
				starved = starved(container, ingredients, allocation);
			}
			fetchMissing(container, self, level.getGameTime(), network, ingredients, allocation);
		}
		// Chaque exemplaire ne compte que pour un ingrédient (fer ×2 et lingots ×2 demandent 4 lingots).
		if (!IngredientAllocation.of(container, inputFrom, inputTo, ingredients).complete()) {
			status = MachineStatus.MISSING_INGREDIENTS;
			return false;
		}
		ItemStack product = cachedProduct;
		if (ItemTransfer.spaceFor(container, outputFrom, outputTo, product, false) < product.getCount()) {
			status = MachineStatus.BLOCKED;
			return false;
		}
		if (power <= 0) {
			// Prête mais sans énergie : elle continue d'en demander.
			status = MachineStatus.NO_POWER;
			return true;
		}

		status = MachineStatus.WORKING;
		progress += speed * power;
		if (progress >= duration) {
			if (!IngredientAllocation.consume(container, inputFrom, inputTo, ingredients)) {
				// Contenu vérifié plus haut : ne devrait pas arriver. Rien n'est consommé ni produit.
				status = MachineStatus.MISSING_INGREDIENTS;
				return false;
			}
			progress = 0;
			// La machine écrit dans ses propres sorties : pas de règle de placement extérieure.
			ItemTransfer.insert(container, outputFrom, outputTo, product, false);
			remove(0, 1);
		}
		return true;
	}

	/** Va chercher les ingrédients manquants : dans le réseau de la machine d'abord, puis à travers les trieurs voisins. */
	private void fetchMissing(Container container, ConveyorEndpoint self, long now, ConveyorNetwork network,
		List<AssemblingRecipe.CountedIngredient> ingredients, IngredientAllocation allocation) {
		boolean mayRequest = !network.gates().isEmpty() && now >= nextRequest;
		boolean requested = false;
		int received = 0;
		for (int i = 0; i < ingredients.size(); i++) {
			int left = allocation.missing(i);
			if (left <= 0) {
				continue;
			}
			Ingredient ingredient = ingredients.get(i).ingredient();
			left -= network.pull(ingredient, left, self, container, inputFrom, inputTo);
			if (left <= 0 || !mayRequest) {
				continue;
			}
			requested = true;
			for (Holder<Item> item : ingredient.items().toList()) {
				int moved = network.request(item.value(), ingredient, left, self, container, inputFrom, inputTo);
				received += moved;
				left -= moved;
				if (left <= 0) {
					break;
				}
			}
		}
		if (requested && received == 0) {
			nextRequest = now + REQUEST_RETRY;
		}
	}

	/** Manque-t-il un ingrédient sans une seule place pour lui dans les entrées ? */
	private boolean starved(Container container, List<AssemblingRecipe.CountedIngredient> ingredients, IngredientAllocation allocation) {
		for (int i = 0; i < ingredients.size(); i++) {
			if (allocation.missing(i) > 0 && !hasRoom(container, ingredients.get(i).ingredient())) {
				return true;
			}
		}
		return false;
	}

	private boolean hasRoom(Container container, Ingredient ingredient) {
		for (int slot = inputFrom; slot < inputTo; slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.isEmpty() || stack.getCount() < stack.getMaxStackSize() && ingredient.test(stack)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * L'entrée {@code slot} peut-elle repartir ? Oui si elle ne sert à aucun élément de la file, écran fermé ; et, écran ouvert ou non,
	 * si la tête manque de place et n'a pas besoin de cette pile-là. Relu à chaque prise : une pile dont la tête a besoin ne part jamais.
	 */
	boolean releases(Container container, Level level, int slot, boolean viewed) {
		ItemStack stack = container.getItem(slot);
		if (slot < inputFrom || slot >= inputTo || stack.isEmpty()) {
			return false;
		}
		return !viewed && !usedByQueue(level, stack) || starved && !neededByHead(container, level, slot);
	}

	/** La tête manquerait-elle de l'objet de l'entrée {@code slot} si cette pile partait ? */
	private boolean neededByHead(Container container, Level level, int slot) {
		RecipeHolder<AssemblingRecipe> head = entries.isEmpty() ? null : MachineRecipes.assembling(level, entries.getFirst().recipe());
		if (head == null) {
			return false;
		}
		ItemStack stack = container.getItem(slot);
		int needed = 0;
		for (AssemblingRecipe.CountedIngredient ingredient : head.value().ingredients()) {
			if (ingredient.ingredient().test(stack)) {
				needed += ingredient.count();
			}
		}
		for (int other = inputFrom; other < inputTo && needed > 0; other++) {
			if (other != slot && ItemStack.isSameItemSameComponents(container.getItem(other), stack)) {
				needed -= container.getItem(other).getCount();
			}
		}
		return needed > 0;
	}

	/**
	 * Renvoie vers les cargos du réseau les entrées en trop ({@link #releases}) : sinon elles finissent par
	 * occuper tous les emplacements. Sans place, elles restent.
	 */
	private void returnInputs(Container container, ConveyorEndpoint self, Level level, ConveyorNetwork network, boolean viewed) {
		for (int slot = inputFrom; slot < inputTo; slot++) {
			if (!releases(container, level, slot, viewed)) {
				continue;
			}
			ItemStack stack = container.getItem(slot);
			ItemStack rest = network.push(stack, self);
			if (rest.getCount() != stack.getCount()) {
				container.setItem(slot, rest);
			}
		}
	}

	/** L'objet est-il un ingrédient d'un élément de la file ? */
	private boolean usedByQueue(Level level, ItemStack stack) {
		for (Entry entry : entries) {
			RecipeHolder<AssemblingRecipe> holder = MachineRecipes.assembling(level, entry.recipe());
			if (holder != null && usedBy(holder.value(), stack)) {
				return true;
			}
		}
		return false;
	}

	private static boolean usedBy(AssemblingRecipe recipe, ItemStack stack) {
		for (AssemblingRecipe.CountedIngredient ingredient : recipe.ingredients()) {
			if (ingredient.ingredient().test(stack)) {
				return true;
			}
		}
		return false;
	}

	private @Nullable RecipeHolder<AssemblingRecipe> headRecipe(Level level, ResourceKey<Recipe<?>> key) {
		SynchronizedRecipes source = level.recipeAccess().getSynchronizedRecipes();
		if (source != cachedSource || !key.equals(cachedKey)) {
			cachedSource = source;
			cachedKey = key;
			cachedHolder = MachineRecipes.assembling(level, key);
			cachedProduct = cachedHolder != null ? cachedHolder.value().result().create() : ItemStack.EMPTY;
		}
		return cachedHolder;
	}

	float progressRatio() {
		return duration > 0 && !entries.isEmpty() ? (float) Math.min(1.0, progress / duration) : 0;
	}

	MachineStatus status() {
		return status;
	}

	void save(ValueOutput output) {
		output.putDouble("assembly_progress", progress);
		ValueOutput.TypedOutputList<Entry> queue = output.list("queue", Entry.CODEC);
		entries.forEach(queue::add);
	}

	/** Entrée par entrée : une entrée illisible est signalée (journal du chargement) et ignorée, pas toute la file. */
	void load(ValueInput input) {
		progress = input.getDoubleOr("assembly_progress", 0.0);
		entries.clear();
		for (Entry entry : input.listOrEmpty("queue", Entry.CODEC)) {
			if (entries.size() >= MachineMenu.QUEUE_SLOTS) {
				break;
			}
			if (entry.count() > 0) {
				entries.add(entry);
			}
		}
	}

	/** Élément de la file : recette et quantité restante. */
	record Entry(ResourceKey<Recipe<?>> recipe, int count) {
		static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Recipe.KEY_CODEC.fieldOf("recipe").forGetter(Entry::recipe),
			ExtraCodecs.POSITIVE_INT.fieldOf("count").forGetter(Entry::count)
		).apply(instance, Entry::new));
	}
}
