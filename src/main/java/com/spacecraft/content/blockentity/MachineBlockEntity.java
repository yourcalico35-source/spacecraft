package com.spacecraft.content.blockentity;

import com.spacecraft.content.block.machine.RefineryBlock;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.content.menu.MachineMenu;
import com.spacecraft.content.menu.SEMenu;
import com.spacecraft.content.recipe.AssemblingRecipe;
import com.spacecraft.content.recipe.MachineRecipes;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionGate;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ItemOrder;
import com.spacecraft.survival.SuitStation;
import com.spacecraft.survival.respawn.RespawnPoint;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Machine de production (kit de survie, raffinerie, assembleur) : inventaire, consommation
 * électrique et procédés de raffinage et/ou d'assemblage. Elle tire ses entrées du réseau de
 * convoyeurs et y pousse ses sorties ; sans énergie, elle s'arrête ; rationnée, elle ralentit.
 * Une satisfaction qui n'a pas été résolue ce tick-ci ou le précédent vaut 0 : une machine que
 * plus aucun réseau ne résout ne travaille pas sur sa dernière valeur.
 * Tout accès au monde passe par le {@link GridContext} du tick (règle R1).
 *
 * <p>File d'assemblage ({@link AssemblyQueue}) : les ingrédients demandés traversent les trieurs voisins et restent dans la machine
 * jusqu'à la fin de la file. File vide et écran fermé, ce qui reste repart vers les cargos, et devient un stock comme un autre
 * ({@link #canConveyorExtract}) : un trieur le reprend même sans cargo sur le réseau de la machine. De même, pendant la file, pour ce
 * qui n'y sert à rien ou prend la place d'un ingrédient de la tête. Les actions {@code craft} et
 * {@code queue_clear} commandent la file sans ouvrir l'écran.
 *
 * <p>Kit de survie (P5) : il soigne et recharge aussi la combinaison des joueurs qui ont son menu ouvert
 * ({@link SuitStation}, électrolyse de leur glace sans réseau de gaz), sa demande s'ajoutant à celle des machines, et
 * sert de point de réapparition.
 *
 * <p>Raffinerie (refonte M7) : état visible {@link RefineryBlock#ACTIVE} (four allumé) = {@link #refiningActive}, recopié sur toutes
 * ses cases par {@link VisualStateSync#writeCells} <b>seulement quand il change</b> (valeur voulue différente de celle de la case
 * principale), à la pose et au chargement (demande), et au battement de {@value #VISUAL_UPDATE_INTERVAL} ticks (une case d'un chunk
 * voisin pas encore chargée est rattrapée) : aucune mise à jour de bloc tant que l'état ne change pas. L'état est sauvegardé avec les
 * blocs ; à la relecture, un four allumé garde sa lueur le temps de reprendre ({@value #ACTIVE_HOLD_TICKS} ticks), puis l'état est
 * recalculé.
 */
public class MachineBlockEntity extends SEContainerBlockEntity implements PowerConsumer, ConveyorEndpoint, WorldlyContainer, RespawnPoint,
	ActionGate {
	private final MachineKind kind;
	private final MachineLayout layout;
	private final @Nullable RefiningProcess refining;
	private final @Nullable AssemblyQueue assembly;
	private final MachineRecipes.AssemblyIndex recipeIndex;
	private final int[] accessibleSlots;
	private final ContainerData data = new MachineData();
	/** Satisfaction reçue à la dernière résolution (0 si aucune énergie n'avait été demandée), horodatée. */
	private final SuppliedPower supplied = new SuppliedPower();
	private long lastWorkTick = Long.MIN_VALUE;
	private int conveyorCooldown;
	/** Le prochain tour de convoyeur ne demande pas de minerai ({@link #pullRefiningInput}). */
	private boolean skipOreRequest;
	/** Un joueur a l'écran ouvert : mis à l'ouverture, relu à chaque tour de convoyeur tant qu'il est vrai. */
	private boolean viewed;
	/** Soin et recharge de la combinaison (kit de survie seulement). */
	private final @Nullable SuitStation station;
	/** Raffinerie : recopie de l'état visible {@code active} (null pour les autres machines, sans état visible). */
	private final @Nullable VisualStateSync visual;
	/** Dernier tick où le raffinage a avancé (procédé alimenté, entrée raffinable, sortie libre). */
	private long lastRefiningTick = Long.MIN_VALUE;
	/** Premier tick après la pose ou la relecture encore à venir : un four relu allumé garde sa lueur le temps de reprendre. */
	private boolean resumePending = true;

	public MachineBlockEntity(MachineKind kind, BlockPos pos, BlockState state) {
		super(kind.blockEntityType(), pos, state, kind.layout().size());
		this.kind = kind;
		this.layout = kind.layout();
		BlockDefinitions.MachineDefinition definition = kind.definition();
		this.refining = layout.refines() && definition.refiningSpeed() > 0
			? new RefiningProcess(layout.refineInput(), layout.refineOutFrom(), layout.refineOutTo(), definition.refiningSpeed(), definition.refiningYield())
			: null;
		this.assembly = layout.assembles() && definition.assemblySpeed() > 0
			? new AssemblyQueue(layout.assemblyInFrom(), layout.assemblyInTo(), layout.outputFrom(), layout.outputTo(), definition.assemblySpeed(), kind.basicRecipesOnly())
			: null;
		this.recipeIndex = new MachineRecipes.AssemblyIndex(kind.basicRecipesOnly());
		this.accessibleSlots = IntStream.range(0, layout.size()).toArray();
		this.station = kind == MachineKind.SURVIVAL_KIT ? new SuitStation(BlockDefinitions.SURVIVAL_KIT_STATION) : null;
		this.visual = kind == MachineKind.REFINERY ? new VisualStateSync(VISUAL_UPDATE_INTERVAL) : null;
		// Décalage pour que les machines voisines n'échangent pas toutes au même tick.
		this.conveyorCooldown = Math.floorMod(pos.hashCode(), BlockDefinitions.CONVEYOR_INTERVAL) + 1;
	}

	public MachineKind kind() {
		return kind;
	}

	/** Battement de la recopie de l'état visible de la raffinerie (rattrapage des cases sautées). */
	private static final int VISUAL_UPDATE_INTERVAL = 10;
	/**
	 * Le four de la raffinerie reste allumé ce nombre de ticks après son dernier tick de raffinage : entre deux minerais, l'entrée vide
	 * attend le prochain tirage du réseau (tous les {@code CONVEYOR_INTERVAL} ticks), et le four ne clignote pas.
	 */
	public static final int ACTIVE_HOLD_TICKS = 2 * BlockDefinitions.CONVEYOR_INTERVAL;

	// --- Tick -------------------------------------------------------------------------------

	/**
	 * Sous son seuil critique (P4), la machine ne fait rien : ni convoyeurs, ni travail, ni demande d'énergie (le four d'une raffinerie
	 * s'éteint).
	 */
	@Override
	public void serverTick(GridContext context) {
		Level level = context.level();
		if (!isWorking()) {
			// Machine éteinte depuis son écran, puis écran fermé : ses entrées redeviennent un stock.
			viewed = viewed && SEMenu.isOpenOn(level, this);
			updateVisual(context);
			return;
		}
		boolean conveyorTurn = --conveyorCooldown <= 0;
		ConveyorNetwork network = null;
		if (conveyorTurn) {
			conveyorCooldown = BlockDefinitions.CONVEYOR_INTERVAL;
			viewed = viewed && SEMenu.isOpenOn(level, this);
			network = context.grid().conveyorNetwork(gridPos());
			if (network != null) {
				pushOutputs(network);
				pullRefiningInput(level, network);
			}
		}

		double power = supplied.get(level.getGameTime());
		boolean working = false;
		if (refining != null) {
			working |= refining.tick(this, level, power);
			if (refining.status() == MachineStatus.WORKING) {
				lastRefiningTick = level.getGameTime();
			}
		}
		if (assembly != null) {
			working |= assembly.tick(this, this, level, power, network, keepsInputs());
		}
		if (working) {
			lastWorkTick = level.getGameTime();
		}
		if (station != null) {
			station.tick(context, this, power);
		}
		updateVisual(context);
	}

	/**
	 * Raffinage en cours, au sens de l'état visible (four allumé) : en service, et le procédé a avancé (alimenté, entrée raffinable,
	 * sortie libre) dans les {@link #ACTIVE_HOLD_TICKS} derniers ticks. Faux sans procédé de raffinage, à l'arrêt faute d'énergie, de
	 * minerai ou de place en sortie.
	 */
	public boolean refiningActive() {
		return refining != null && level != null && isWorking() && lastRefiningTick != Long.MIN_VALUE
			&& level.getGameTime() - lastRefiningTick <= ACTIVE_HOLD_TICKS;
	}

	/** Raffinerie : recopie de {@link #refiningActive} sur ses cases, au changement, à la demande et au battement seulement. */
	private void updateVisual(GridContext context) {
		if (visual == null) {
			return;
		}
		BlockState state = getBlockState();
		if (!state.hasProperty(RefineryBlock.ACTIVE)) {
			return;
		}
		long now = context.level().getGameTime();
		boolean shown = state.getValue(RefineryBlock.ACTIVE);
		if (resumePending) {
			resumePending = false;
			if (shown && lastRefiningTick == Long.MIN_VALUE) {
				lastRefiningTick = now;
			}
		}
		boolean wanted = refiningActive();
		boolean requested = visual.takeRequest();
		if (!requested && wanted == shown && !visual.periodic(now)) {
			return;
		}
		VisualStateSync.writeCells(context, gridPos(), state, RefineryBlock.ACTIVE, wanted);
	}

	/**
	 * Écran ouvert, les entrées restent là, pour le joueur qui les remplit ; sauf quand le raffinage d'un kit de survie, qui range ses
	 * lingots dans les mêmes emplacements, n'a plus de place.
	 */
	private boolean keepsInputs() {
		return viewed && !(refining != null && refining.status() == MachineStatus.BLOCKED);
	}

	/** Pousse le contenu des sorties vers les cargos du réseau. */
	private void pushOutputs(ConveyorNetwork network) {
		for (int slot = layout.outputFrom(); slot < layout.outputTo(); slot++) {
			ItemStack stack = getItem(slot);
			if (!stack.isEmpty()) {
				ItemStack rest = network.push(stack, this);
				if (rest.getCount() != stack.getCount()) {
					setItem(slot, rest);
				}
			}
		}
	}

	/**
	 * Remplit l'emplacement de minerai depuis le réseau (même objet, ou tout objet raffinable s'il est vide).
	 *
	 * <p>Machine qui ne raffine pas ({@link #refiningActive}) et rien de trouvé dans tout le réseau : la demande suivante saute un tour. Le
	 * minerai qui arrive attend donc au plus deux tours (une seconde) ; une machine qui raffine demande à chaque tour.
	 */
	private void pullRefiningInput(Level level, ConveyorNetwork network) {
		if (refining == null) {
			return;
		}
		if (skipOreRequest) {
			skipOreRequest = false;
			return;
		}
		int slot = layout.refineInput();
		ItemStack current = getItem(slot);
		int space = current.isEmpty() ? 64 : Math.min(getMaxStackSize(current), current.getMaxStackSize()) - current.getCount();
		if (space <= 0) {
			return;
		}
		Predicate<ItemStack> wanted = current.isEmpty() ? MachineRecipes.refinable(level) : stack -> ItemStack.isSameItemSameComponents(stack, current);
		skipOreRequest = network.pull(wanted, space, this, this, slot, slot + 1) == 0 && !refiningActive();
	}

	// --- Énergie ----------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return kind.priority();
	}

	/**
	 * Demande la puissance nominale tant que la machine travaille (tickée au tick précédent), plus celle du soin (kit),
	 * et rien sous le seuil critique (P4).
	 */
	@Override
	public double demand() {
		if (!isWorking()) {
			return 0;
		}
		double machine = isProcessing() ? kind.definition().powerMW() : 0;
		return station != null && level != null ? machine + station.demand(level.getGameTime()) : machine;
	}

	/** Machine au travail et, pour le kit de survie, soin en cours en même temps. */
	@Override
	public double maxDemand() {
		return kind.definition().powerMW() + (station != null ? station.maxDemand() : 0.0);
	}

	/** Kit de survie : un joueur est soigné ou rechargé (affichage). */
	public boolean treating() {
		return station != null && level != null && station.treating(level.getGameTime());
	}

	// --- Réapparition (kit de survie) -----------------------------------------------------------------

	@Override
	public boolean isRespawnStation() {
		return station != null;
	}

	@Override
	public @Nullable BlockPos respawnCell(GridContext context) {
		return station != null ? SuitStation.arrivalCell(context, gridPos(), getBlockState()) : null;
	}

	@Override
	public boolean respawnAvailable(GridContext context) {
		return station != null && isWorking() && SuitStation.respawnPowered(context, gridPos());
	}

	@Override
	public float respawnYaw() {
		return SuitStation.facingYaw(getBlockState());
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0 ? satisfaction : 0, level.getGameTime());
		}
	}

	public boolean isProcessing() {
		return level != null && level.getGameTime() - lastWorkTick <= 1 && lastWorkTick != Long.MIN_VALUE;
	}

	/** Satisfaction en vigueur : celle de la dernière résolution si elle date de ce tick ou du précédent, sinon 0. */
	public double satisfaction() {
		return level != null ? supplied.get(level.getGameTime()) : 0;
	}

	/** Avancement de l'objet en cours de raffinage, de 0 à 1 (0 si la machine ne raffine pas). */
	public float refiningProgress() {
		return refining != null ? refining.progressRatio() : 0;
	}

	/** Avancement de l'élément en tête de file, de 0 à 1 (0 si la machine n'assemble pas). */
	public float assemblyProgress() {
		return assembly != null ? assembly.progressRatio() : 0;
	}

	// --- File d'assemblage (actions du menu) ---------------------------------------------------

	/** Ajoute des composants à la file ; {@code recipeIndex} indexe la liste triée de cette machine. */
	public boolean enqueue(int recipeIndex, int count) {
		if (assembly == null || level == null) {
			return false;
		}
		RecipeHolder<AssemblingRecipe> holder = this.recipeIndex.byIndex(level, recipeIndex);
		if (holder == null) {
			return false;
		}
		boolean wasEmpty = assembly.entries().isEmpty();
		boolean added = assembly.add(holder.id(), count);
		if (added) {
			setChanged();
			if (wasEmpty) {
				// Nouvelle tête de file : tirer ses ingrédients dès le prochain tick.
				conveyorCooldown = 0;
			}
		}
		return added;
	}

	/**
	 * Commande de {@code count} exemplaires de {@code item} (action {@code craft}) : recette de la machine qui le fabrique, arrondie au
	 * lot supérieur ; prise au tour de convoyeur suivant. Faux si la machine ne sait pas le fabriquer ou si sa file est pleine.
	 */
	public boolean craft(Item item, int count) {
		RecipeHolder<AssemblingRecipe> holder = recipeFor(item);
		if (assembly == null || holder == null || count <= 0) {
			return false;
		}
		if (!assembly.order(holder.id(), Math.ceilDiv(count, Math.max(1, holder.value().result().count())))) {
			return false;
		}
		setChanged();
		return true;
	}

	/** Vide la file d'assemblage ; vrai si elle contenait quelque chose. */
	public boolean clearQueue() {
		if (assembly == null || !assembly.clear()) {
			return false;
		}
		setChanged();
		return true;
	}

	/** Exemplaires de {@code item} encore à fabriquer (null : de tous les objets de la file). */
	public int queued(@Nullable Item item) {
		if (assembly == null || level == null) {
			return 0;
		}
		int total = 0;
		for (AssemblyQueue.Entry entry : assembly.entries()) {
			RecipeHolder<AssemblingRecipe> holder = MachineRecipes.assembling(level, entry.recipe());
			if (holder != null && (item == null || holder.value().result().create().is(item))) {
				total += entry.count() * Math.max(1, holder.value().result().count());
			}
		}
		return total;
	}

	/** Première recette de cette machine qui fabrique {@code item}, ou null. */
	private @Nullable RecipeHolder<AssemblingRecipe> recipeFor(Item item) {
		if (assembly == null || level == null) {
			return null;
		}
		for (RecipeHolder<AssemblingRecipe> holder : recipeIndex.recipes(level)) {
			if (holder.value().result().create().is(item)) {
				return holder;
			}
		}
		return null;
	}

	/**
	 * État du moment ({@link MachineStatus}, propriété {@code status}) : de la file si elle a quelque chose à faire, du raffinage sinon ;
	 * à l'arrêt ou hors service, rien à faire.
	 */
	public MachineStatus status() {
		if (!isWorking()) {
			return MachineStatus.IDLE;
		}
		if (assembly != null && assembly.status() != MachineStatus.IDLE || refining == null) {
			return assembly != null ? assembly.status() : MachineStatus.IDLE;
		}
		return refining.status();
	}

	@Override
	public boolean refuses(String actionId) {
		return false;
	}

	/**
	 * Refuse une commande d'objet inconnu ou que la machine ne sait pas fabriquer. File pleine : dit au joueur seulement ; pour un
	 * automatisme, jugé à l'exécution, car un programme peut vider la file dans le même lancement ({@code AutopilotActions}, IMP-2).
	 */
	@Override
	public boolean refuses(String actionId, Agent agent, ActionArg arg) {
		return craftRefusal(actionId, arg, agent instanceof Agent.PlayerAgent) != null;
	}

	@Override
	public boolean tellRefusal(String actionId, ServerPlayer player, ActionArg arg) {
		Component message = craftRefusal(actionId, arg, true);
		if (message == null) {
			return false;
		}
		player.sendOverlayMessage(message);
		return true;
	}

	private @Nullable Component craftRefusal(String actionId, ActionArg arg, boolean full) {
		if (!actionId.equals("craft") || assembly == null) {
			return null;
		}
		String text = arg instanceof ActionArg.Text value ? value.value() : "";
		ItemOrder order = ItemOrder.parse(text);
		if (order == null) {
			return Component.translatable("message.spacecraft.craft.unreadable", text);
		}
		RecipeHolder<AssemblingRecipe> holder = recipeFor(order.item());
		if (holder == null) {
			return Component.translatable("message.spacecraft.craft.no_recipe", order.item().getDefaultInstance().getHoverName());
		}
		return !full || assembly.accepts(holder.id()) ? null : Component.translatable("message.spacecraft.craft.queue_full");
	}

	/** Nombre d'entrées dans la file d'assemblage. */
	public int queueLength() {
		return assembly == null ? 0 : assembly.entries().size();
	}

	/** Quantité restante de l'entrée {@code entryIndex} de la file (0 si absente). */
	public int queueCount(int entryIndex) {
		return assembly == null || entryIndex < 0 || entryIndex >= assembly.entries().size() ? 0 : assembly.entries().get(entryIndex).count();
	}

	public boolean dequeue(int entryIndex, int count) {
		boolean removed = assembly != null && assembly.remove(entryIndex, count);
		if (removed) {
			setChanged();
		}
		return removed;
	}

	// --- Inventaire ---------------------------------------------------------------------------

	/**
	 * Emplacement accepté (joueur, entonnoir, réseau, autre mod) ? Les sorties sont réservées à la
	 * machine, l'entrée de raffinage aux objets raffinables, les entrées d'assemblage aux ingrédients
	 * des recettes de la machine. La machine elle-même écrit dans ses sorties sans passer par ici.
	 */
	public static boolean canPlace(MachineKind kind, @Nullable Level level, int slot, ItemStack stack) {
		MachineLayout layout = kind.layout();
		if (level == null || layout.isOutput(slot)) {
			return false;
		}
		if (slot == layout.refineInput()) {
			return MachineRecipes.isRefinable(level, stack);
		}
		if (slot >= layout.assemblyInFrom() && slot < layout.assemblyInTo()) {
			return MachineRecipes.isAssemblyIngredient(level, stack, kind.basicRecipesOnly());
		}
		return false;
	}

	@Override
	public boolean canPlaceItem(int slot, ItemStack stack) {
		return canPlace(kind, level, slot, stack);
	}

	@Override
	public int[] getSlotsForFace(Direction direction) {
		return accessibleSlots;
	}

	/** Entrées automatiques (entonnoirs) : jamais dans les sorties. */
	@Override
	public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction direction) {
		return canPlace(kind, level, slot, stack);
	}

	@Override
	public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction direction) {
		return layout.isOutput(slot);
	}

	@Override
	public Container conveyorInventory() {
		return this;
	}

	/** Sorties ; et entrées d'assemblage en trop ({@link AssemblyQueue#releases}). */
	@Override
	public boolean canConveyorExtract(int slot) {
		return layout.isOutput(slot) || assembly != null && level != null && assembly.releases(this, level, slot, keepsInputs());
	}

	@Override
	public boolean canConveyorInsert(int slot, ItemStack stack) {
		return false;
	}

	@Override
	public boolean takesDeposits() {
		return false;
	}

	// --- Menu et sauvegarde ---------------------------------------------------------------------

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		viewed = true;
		return new MachineMenu(kind, containerId, inventory, this, data, this);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		if (refining != null) {
			refining.load(input);
		}
		if (assembly != null) {
			assembly.load(input);
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (refining != null) {
			refining.save(output);
		}
		if (assembly != null) {
			assembly.save(output);
		}
	}

	/** Valeurs synchronisées vers l'écran (shorts), voir {@link MachineMenu}. */
	private final class MachineData implements ContainerData {
		@Override
		public int get(int index) {
			if (index == MachineMenu.DATA_STATION) {
				return treating() ? 1 : 0;
			}
			if (index >= MachineMenu.DATA_QUEUE && level != null) {
				return queueValue(index - MachineMenu.DATA_QUEUE);
			}
			return switch (index) {
				case MachineMenu.DATA_REFINE_PROGRESS -> Math.round(refiningProgress() * 1000);
				case MachineMenu.DATA_ASSEMBLY_PROGRESS -> Math.round(assemblyProgress() * 1000);
				case MachineMenu.DATA_REFINE_STATUS -> refining != null ? refining.status().ordinal() : 0;
				case MachineMenu.DATA_ASSEMBLY_STATUS -> assembly != null ? assembly.status().ordinal() : 0;
				case MachineMenu.DATA_SATISFACTION -> (int) Math.round(satisfaction() * 1000);
				case MachineMenu.DATA_DEMAND -> MachineMenu.encodePower(demand());
				default -> 0;
			};
		}

		private int queueValue(int offset) {
			if (assembly == null) {
				return 0;
			}
			int entry = offset / 2;
			List<AssemblyQueue.Entry> entries = assembly.entries();
			if (entry >= entries.size()) {
				return 0;
			}
			return offset % 2 == 0 ? recipeIndex.indexOf(level, entries.get(entry).recipe()) + 1 : entries.get(entry).count();
		}

		@Override
		public void set(int index, int value) {
		}

		@Override
		public int getCount() {
			return MachineMenu.DATA_COUNT;
		}
	}
}
