package com.spacecraft.ship.grid;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.content.BlockExperience;
import com.spacecraft.mixin.AbstractFurnaceBlockEntityAccessor;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSaves;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.stats.Stats;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.BlastFurnaceMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.inventory.SmokerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.entity.FuelValues;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Four, haut fourneau ou fumoir de vanilla à bord d'un vaisseau (serveur), hébergé par {@link ShipBlockEntityHost} comme nos
 * machines (règle R2) : position locale, vrai niveau, jamais inscrit dans un chunk. Contenu, avancement et NBT sont ceux de la block
 * entity vanilla dont il hérite : assemblé ou désassemblé, il reste le même four.
 *
 * <p>La cuisson est rejouée ici ({@link #cook}) et non par {@code AbstractFurnaceBlockEntity#serverTick} : cette méthode écrit le bloc
 * allumé et prévient les voisins dans le monde, à la position qu'on lui donne, qui serait ici une position locale. Aucun code de
 * vanilla ne reçoit donc à la fois ce niveau et cette position ; {@code ShipFurnaceGameTests} compare les deux cuissons tick par tick.
 *
 * <p>Un four n'est tické que s'il brûle ou refroidit : éteint, vide ou bloqué, il ne coûte rien jusqu'au prochain changement de son
 * contenu ({@link #setChanged}).
 */
public final class ShipFurnace extends AbstractFurnaceBlockEntity {
	/** Un crépitement toutes les 3 s environ en moyenne (ticks), comme en entend un joueur proche d'un four du monde. */
	private static final int CRACKLE_INTERVAL = 60;

	private interface MenuFactory {
		AbstractContainerMenu create(int containerId, Inventory inventory, Container container, ContainerData data);
	}

	/** Les trois fours de vanilla. Ceux des autres mods restent inertes à bord : rien ne dit comment ils cuisent. */
	private enum Kind {
		FURNACE(Blocks.FURNACE, BlockEntityTypes.FURNACE, RecipeType.SMELTING, 1, "container.furnace", SoundEvents.FURNACE_FIRE_CRACKLE,
			Stats.INTERACT_WITH_FURNACE, FurnaceMenu::new),
		BLAST_FURNACE(Blocks.BLAST_FURNACE, BlockEntityTypes.BLAST_FURNACE, RecipeType.BLASTING, 2, "container.blast_furnace",
			SoundEvents.BLASTFURNACE_FIRE_CRACKLE, Stats.INTERACT_WITH_BLAST_FURNACE, BlastFurnaceMenu::new),
		SMOKER(Blocks.SMOKER, BlockEntityTypes.SMOKER, RecipeType.SMOKING, 2, "container.smoker", SoundEvents.SMOKER_SMOKE,
			Stats.INTERACT_WITH_SMOKER, SmokerMenu::new);

		private static final Kind[] VALUES = values();

		private final Block block;
		private final BlockEntityType<?> type;
		private final RecipeType<? extends AbstractCookingRecipe> recipes;
		/** Un combustible y dure ce nombre de fois moins longtemps que dans un four. */
		private final int fuelDivisor;
		private final Component title;
		private final SoundEvent crackle;
		private final Identifier openedStat;
		private final MenuFactory menu;

		Kind(Block block, BlockEntityType<?> type, RecipeType<? extends AbstractCookingRecipe> recipes, int fuelDivisor, String title,
			SoundEvent crackle, Identifier openedStat, MenuFactory menu) {
			this.block = block;
			this.type = type;
			this.recipes = recipes;
			this.fuelDivisor = fuelDivisor;
			this.title = Component.translatable(title);
			this.crackle = crackle;
			this.openedStat = openedStat;
			this.menu = menu;
		}

		static @Nullable Kind of(BlockState state) {
			for (Kind kind : VALUES) {
				if (state.is(kind.block)) {
					return kind;
				}
			}
			return null;
		}
	}

	private final Kind kind;
	private final ShipEntity ship;
	private final ShipBlockEntityHost host;
	private final RecipeManager.CachedCheck<SingleRecipeInput, ? extends AbstractCookingRecipe> recipes;
	/** Dans la liste des fours à ticker de l'hôte (tenu par lui). */
	boolean awake;

	private ShipFurnace(Kind kind, ShipEntity ship, ShipBlockEntityHost host, BlockPos pos, BlockState state) {
		super(kind.type, pos, state, kind.recipes);
		this.kind = kind;
		this.ship = ship;
		this.host = host;
		this.recipes = RecipeManager.createCheck(kind.recipes);
		setLevel(ship.level());
	}

	/** Bloc de four qui fonctionne à bord ? */
	public static boolean supports(BlockState state) {
		return state.getBlock() instanceof AbstractFurnaceBlock && Kind.of(state) != null;
	}

	/**
	 * Four du bloc local {@code pos}, relu de {@code data} (null : vide). Null si ces données ne se relisent pas en entier (autre type de
	 * block entity, objet d'un mod retiré) : l'appelant garde alors le NBT tel quel.
	 */
	static @Nullable ShipFurnace load(ShipEntity ship, ShipBlockEntityHost host, BlockPos pos, BlockState state, @Nullable CompoundTag data) {
		Kind kind = Kind.of(state);
		if (kind == null) {
			return null;
		}
		ShipFurnace furnace = new ShipFurnace(kind, ship, host, pos, state);
		if (data == null) {
			return furnace;
		}
		String problem;
		Identifier savedType = data.getString("id").map(Identifier::tryParse).orElse(null);
		if (savedType != null && !savedType.equals(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(kind.type))) {
			problem = "données de " + savedType;
		} else {
			ProblemReporter.Collector reporter = new ProblemReporter.Collector(furnace.problemPath());
			try {
				furnace.loadWithComponents(TagValueInput.create(reporter, ship.level().registryAccess(), data));
				problem = reporter.isEmpty() ? null : reporter.getTreeReport();
			} catch (RuntimeException e) {
				problem = e.toString();
			}
		}
		if (problem != null) {
			SpaceCraft.LOGGER.error("Vaisseau {} : four illisible en {} ({}), laissé inerte : {} ; NBT conservé : {}", ship.getId(),
				pos.toShortString(), state, problem, data);
			return null;
		}
		return furnace;
	}

	// --- Cuisson --------------------------------------------------------------------------------------

	/**
	 * Un tick de cuisson : mêmes règles, dans le même ordre, que {@code AbstractFurnaceBlockEntity#serverTick}, le bloc allumé étant écrit
	 * dans le vaisseau. Renvoie faux si le tick suivant ne changerait rien : ni feu, ni refroidissement, et rien à allumer.
	 */
	boolean cook(ServerLevel level) {
		int lit = Math.max(dataAccess.get(DATA_LIT_TIME) - 1, 0);
		int before = dataAccess.get(DATA_COOKING_PROGRESS);
		int progress = before;
		ItemStack ingredient = items.get(SLOT_INPUT);
		ItemStack fuel = items.get(SLOT_FUEL);
		if (lit > 0 || !fuel.isEmpty() && !ingredient.isEmpty()) {
			if (ingredient.isEmpty()) {
				progress = 0;
			} else {
				SingleRecipeInput input = new SingleRecipeInput(ingredient);
				RecipeHolder<? extends AbstractCookingRecipe> recipe = recipes.getRecipeFor(input, level).orElse(null);
				if (recipe != null) {
					ItemStack result = recipe.value().assemble(input);
					boolean fits = !result.isEmpty() && fits(result);
					if (fits && lit == 0) {
						lit = getBurnDuration(level.fuelValues(), fuel);
						dataAccess.set(DATA_LIT_DURATION, lit);
						if (lit > 0) {
							consumeFuel(fuel);
						}
					}
					if (!fits || lit <= 0) {
						progress = 0;
					} else if (++progress == dataAccess.get(DATA_COOKING_TOTAL_TIME)) {
						progress = 0;
						dataAccess.set(DATA_COOKING_TOTAL_TIME, recipe.value().cookingTime());
						finish(ingredient, result);
						setRecipeUsed(recipe);
					}
				}
			}
		} else if (progress > 0) {
			progress = Mth.clamp(progress - BURN_COOL_SPEED, 0, dataAccess.get(DATA_COOKING_TOTAL_TIME));
		}
		dataAccess.set(DATA_LIT_TIME, lit);
		dataAccess.set(DATA_COOKING_PROGRESS, progress);
		boolean burning = lit > 0;
		if (getBlockState().getValue(AbstractFurnaceBlock.LIT) != burning) {
			ship.setBlockState(worldPosition, getBlockState().setValue(AbstractFurnaceBlock.LIT, burning));
		}
		if (burning && level.getRandom().nextInt(CRACKLE_INTERVAL) == 0) {
			host.context().playSound(worldPosition, kind.crackle, 1.0F, 1.0F);
		}
		return burning || progress != before;
	}

	private boolean fits(ItemStack result) {
		ItemStack held = items.get(SLOT_RESULT);
		return held.isEmpty() || ItemStack.isSameItemSameComponents(held, result)
			&& held.getCount() + result.getCount() <= Math.min(getMaxStackSize(), result.getMaxStackSize());
	}

	/** Reste du combustible (seau) : celui de la pile, que Fabric laisse un mod choisir selon ses composants. */
	private void consumeFuel(ItemStack fuel) {
		ItemStackTemplate remainder = fuel.getCraftingRemainder();
		fuel.shrink(1);
		if (fuel.isEmpty()) {
			items.set(SLOT_FUEL, remainder != null ? remainder.create() : ItemStack.EMPTY);
		}
	}

	private void finish(ItemStack ingredient, ItemStack result) {
		ItemStack held = items.get(SLOT_RESULT);
		if (held.isEmpty()) {
			items.set(SLOT_RESULT, result.copy());
		} else {
			held.grow(result.getCount());
		}
		if (ingredient.is(Items.WET_SPONGE) && items.get(SLOT_FUEL).is(Items.BUCKET)) {
			items.set(SLOT_FUEL, new ItemStack(Items.WATER_BUCKET));
		}
		ingredient.shrink(1);
	}

	@Override
	protected int getBurnDuration(FuelValues fuelValues, ItemStack stack) {
		return super.getBurnDuration(fuelValues, stack) / kind.fuelDivisor;
	}

	/** Contenu changé : l'hôte ticke de nouveau ce four. Jamais le chunk du monde à cette position locale. */
	@Override
	public void setChanged() {
		host.wake(this);
	}

	/** Vanilla ne prévient que d'un nouvel ingrédient : un combustible posé ou un résultat retiré rallume aussi le four. */
	@Override
	public void setItem(int slot, ItemStack stack) {
		super.setItem(slot, stack);
		setChanged();
	}

	// --- Expérience -----------------------------------------------------------------------------------

	/**
	 * Bloc cassé ou détruit : expérience des cuissons dont le résultat n'a jamais été pris, remise à {@code to} ou, sans joueur, lâchée en
	 * orbes au bloc. À appeler avant de retirer le bloc.
	 */
	public void releaseExperience(ServerLevel level, @Nullable ServerPlayer to) {
		int experience = takeExperience(level);
		if (to != null) {
			BlockExperience.give(to, experience);
		} else {
			ExperienceOrb.award(level, host.context().toWorld(Vec3.atCenterOf(worldPosition)), experience);
		}
	}

	/** Retire et renvoie cette expérience (points) ; la part fractionnaire est tirée au sort, comme vanilla. */
	private int takeExperience(ServerLevel level) {
		int total = 0;
		Reference2IntOpenHashMap<ResourceKey<Recipe<?>>> used = cooked();
		for (Reference2IntMap.Entry<ResourceKey<Recipe<?>>> entry : used.reference2IntEntrySet()) {
			if (level.recipeAccess().byKey(entry.getKey()).map(RecipeHolder::value).orElse(null) instanceof AbstractCookingRecipe recipe) {
				float experience = entry.getIntValue() * recipe.experience();
				total += Mth.floor(experience);
				if (level.getRandom().nextFloat() < Mth.frac(experience)) {
					total++;
				}
			}
		}
		used.clear();
		return total;
	}

	/** Cuissons (recette, nombre) dont le résultat n'a pas encore été pris. */
	private Reference2IntOpenHashMap<ResourceKey<Recipe<?>>> cooked() {
		return ((AbstractFurnaceBlockEntityAccessor) (Object) this).spacecraft$recipesUsed();
	}

	/** Résultat pris : recettes apprises, comme vanilla ; expérience remise au joueur, des orbes resteraient derrière un vaisseau en vol. */
	@Override
	public void awardUsedRecipesAndPopExperience(ServerPlayer player) {
		List<RecipeHolder<?>> learned = new ArrayList<>();
		for (ResourceKey<Recipe<?>> key : cooked().keySet()) {
			player.level().recipeAccess().byKey(key).ifPresent(learned::add);
		}
		int experience = takeExperience(player.level());
		player.awardRecipes(learned);
		for (RecipeHolder<?> recipe : learned) {
			player.triggerRecipeCrafted(recipe, items);
		}
		BlockExperience.give(player, experience);
	}

	// --- Menu -----------------------------------------------------------------------------------------

	/** Clic droit : menu de vanilla, selon la règle des conteneurs cargo ({@link AccessRules}) et le verrou éventuel du four. */
	public void open(ServerPlayer player) {
		BlockOwner owner = AccessRules.ownerOf(host.context(), this);
		if (!AccessRules.mayAccess(player, owner)) {
			player.sendOverlayMessage(AccessRules.deniedMessage(player.level().getServer(), owner, true));
			return;
		}
		if (!canOpen(player)) {
			sendChestLockedNotifications(host.context().toWorld(Vec3.atCenterOf(worldPosition)), player, getDisplayName());
			return;
		}
		if (player.openMenu(this).isPresent()) {
			player.awardStat(kind.openedStat);
		}
	}

	/**
	 * Écran encore valide (revu à chaque tick et avant chaque clic) : four toujours hébergé, joueur à portée du bloc là où est le vaisseau,
	 * accès toujours permis. Vanilla mesurerait la distance à la position locale, et y relirait le bloc du monde.
	 */
	@Override
	public boolean stillValid(Player player) {
		if (isRemoved() || !host.context().canInteract(player, worldPosition) || !AccessRules.mayAccess(player, host.context(), this)) {
			return false;
		}
		if (player instanceof ServerPlayer serverPlayer) {
			ShipSaves.touchedBy(serverPlayer, ship);
		}
		return true;
	}

	@Override
	protected Component getDefaultName() {
		return kind.title;
	}

	@Override
	protected AbstractContainerMenu createMenu(int containerId, Inventory inventory) {
		return kind.menu.create(containerId, inventory, this, dataAccess);
	}
}
