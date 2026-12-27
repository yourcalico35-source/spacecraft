package com.spacecraft.content.blockentity;

import com.spacecraft.content.block.logistics.ConveyorSorterBlock;
import com.spacecraft.content.menu.ConveyorSorterMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.conveyor.ConveyorGate;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.conveyor.SorterFilter;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionGate;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ItemOrder;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopiedExtra;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Trieur de convoyeurs ({@link ConveyorSorterBlock}) : liste de {@value SorterFilter#SIZE} objets fantômes à laisser passer (liste
 * blanche, défaut) ou à bloquer (liste noire), sauvegardée avec son sens ({@link SorterFilter}). Tous les {@link
 * BlockDefinitions#CONVEYOR_INTERVAL} ticks, en service, alimenté et avec un filtre qui laisse passer quelque chose, il fait passer de
 * son arrière vers son avant au plus {@link BlockDefinitions#SORTER_ITEMS_PER_CYCLE} objets permis par le filtre (× satisfaction
 * électrique, au moins 1) : {@link ConveyorNetwork#moveTo}, avec lui-même pour acteur (droits d'échange). Ce que
 * les cargos de l'avant refusent part vers les connecteurs en mode Éjecter à leur propre débit, sans compter dans ce plafond. Les
 * deux côtés sont les réseaux des voisins reliés à ses ports (vues combinées à travers les connecteurs verrouillés comprises) ; même
 * réseau des deux côtés : boucle, rien ne bouge.
 *
 * <p><b>Demandes des assembleurs</b> ({@link ConveyorGate}) : alimenté, il laisse aussi passer, dans les deux sens, les ingrédients permis
 * par son filtre que réclame la file d'une machine, qui les prend directement dans les cargos triés. Réglage {@value #REQUESTS_KEY} (sauvegardé,
 * <b>actif par défaut</b>), dans son écran, l'écran générique, le terminal et les programmes ; sans lui, aucune demande ne passe.
 *
 * <p><b>Jamais un {@code Container} ni un {@code ConveyorEndpoint}</b> : les fantômes ne sont pas des objets réels (ni entonnoir, ni
 * meulage, ni réseau n'y prennent quoi que ce soit). Le menu les voit par un adaptateur ({@link #filterView}) dont l'écriture revérifie
 * le droit de configurer ({@link #mayEditFilter}).
 */
public class ConveyorSorterBlockEntity extends SEBlockEntity implements PowerConsumer, StatusDetail, MenuProvider, ConveyorGate, Configurable,
	ActionGate {
	public static final String REQUESTS_KEY = "requests";
	public static final int FIELD_REQUESTS = ConfigSchema.FIRST_BLOCK_FIELD;
	/** Sens de la liste : 0 laisser passer (liste blanche), 1 bloquer (liste noire). */
	public static final int FIELD_BLACKLIST = ConfigSchema.FIRST_BLOCK_FIELD + 1;
	private static final ConfigSchema SCHEMA = ConfigSchema.of(ConfigField.bool(FIELD_REQUESTS, "gui.spacecraft.config.sorter.requests"),
		ConfigField.choice(FIELD_BLACKLIST, "gui.spacecraft.config.sorter.list", List.of("gui.spacecraft.sorter.allow", "gui.spacecraft.sorter.block")));
	/** La liste d'objets et son sens sont propres à chaque trieur d'une grille : « Coller » seulement, jamais « Appliquer à tous ». */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(FIELD_REQUESTS), List.of(FIELD_BLACKLIST),
		List.of("gui.spacecraft.config.copy.filter"), "gui.spacecraft.config.paste_sorter");
	/** Objets passés depuis moins de tant de ticks : propriété {@code active}, état « Tri en cours ». */
	public static final int ACTIVE_TICKS = 20;
	private static final long NEVER = Long.MIN_VALUE;

	/** État affiché (écran du trieur, terminal), dans l'ordre de priorité. */
	public enum SorterStatus {
		OUT_OF_SERVICE("out_of_service", true),
		OFF("off", false),
		EMPTY_FILTER("empty_filter", true),
		NO_POWER("no_power", true),
		UNLINKED("unlinked", true),
		LOOP("loop", true),
		NO_DESTINATION("no_destination", true),
		FRONT_FULL("front_full", true),
		/** L'avant n'a plus qu'un connecteur Éjecter dont la réserve de débit est épuisée : le trieur attend son tour. */
		EJECT_PACED("eject_paced", false),
		SORTING("sorting", false),
		IDLE("idle", false);

		private final String name;
		private final boolean bad;

		SorterStatus(String name, boolean bad) {
			this.name = name;
			this.bad = bad;
		}

		public String key() {
			return "gui.spacecraft.sorter.status." + name;
		}

		public boolean bad() {
			return bad;
		}

		public static SorterStatus byOrdinal(int ordinal) {
			SorterStatus[] values = values();
			return ordinal >= 0 && ordinal < values.length ? values[ordinal] : IDLE;
		}
	}

	/** Résultat du dernier cycle (transitoire). */
	private enum Outcome {
		NONE, NO_POWER, UNLINKED, LOOP, NO_DESTINATION, FRONT_FULL, EJECT_PACED, IDLE, MOVED
	}

	private final SorterFilter filter = new SorterFilter();
	private final SuppliedPower supplied = new SuppliedPower();
	private final Container filterView = new FilterView();
	private final ContainerData data = new ContainerData() {
		@Override
		public int get(int index) {
			return switch (index) {
				case ConveyorSorterMenu.DATA_ENABLED -> isEnabled() ? 1 : 0;
				case ConveyorSorterMenu.DATA_STATUS -> status().ordinal();
				case ConveyorSorterMenu.DATA_REQUESTS -> requests ? 1 : 0;
				case ConveyorSorterMenu.DATA_BLACKLIST -> filter.blacklist() ? 1 : 0;
				default -> 0;
			};
		}

		@Override
		public void set(int index, int value) {
		}

		@Override
		public int getCount() {
			return ConveyorSorterMenu.DATA_COUNT;
		}
	};
	/** Laisse passer les demandes des assembleurs. */
	private boolean requests = true;
	private int conveyorCooldown;
	/** La liste ne laissait rien passer au dernier tick : le trieur, même allumé, était au repos. */
	private boolean atRest = true;
	/** Curseur de reprise côté arrière ({@link ConveyorNetwork#moveTo}), transitoire. */
	private int cursor;
	private Outcome outcome = Outcome.NONE;
	private long movedTick = NEVER;
	private int lastMoved;

	public ConveyorSorterBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.CONVEYOR_SORTER, pos, state);
		this.conveyorCooldown = Math.floorMod(pos.hashCode(), BlockDefinitions.CONVEYOR_INTERVAL) + 1;
	}

	// --- Filtre -----------------------------------------------------------------------------------------

	/** Filtre (lecture) : ne pas le modifier directement, passer par {@link #setFilterSlot} et {@link #clearFilter}. */
	public SorterFilter filter() {
		return filter;
	}

	/** Met le fantôme de {@code stack} dans l'emplacement (vide : l'efface) ; {@code stack} n'est pas consommé. Vrai s'il a changé. */
	public boolean setFilterSlot(int slot, ItemStack stack) {
		if (!filter.set(slot, stack)) {
			return false;
		}
		setChanged();
		return true;
	}

	/** Vide le filtre ; vrai s'il contenait quelque chose. */
	public boolean clearFilter() {
		if (!filter.clear()) {
			return false;
		}
		setChanged();
		return true;
	}

	/** Bloque les objets de la liste (liste noire) ou ne laisse passer qu'eux (liste blanche) ; vrai si le réglage change. */
	public boolean setBlacklist(boolean blacklist) {
		if (!filter.setBlacklist(blacklist)) {
			return false;
		}
		setChanged();
		return true;
	}

	/** Ajoute l'objet au filtre (premier emplacement libre) ; faux s'il y est déjà ou si le filtre est plein. */
	public boolean addToFilter(Item item) {
		if (!filter.add(item)) {
			return false;
		}
		setChanged();
		return true;
	}

	/** Retire l'objet du filtre ; vrai s'il y était. */
	public boolean removeFromFilter(Item item) {
		if (!filter.remove(item)) {
			return false;
		}
		setChanged();
		return true;
	}

	/** Le joueur peut-il régler le filtre (droit de configurer, refus annoncé) ? À vérifier à chaque modification par le menu. */
	public boolean mayEditFilter(ServerPlayer player) {
		GridContext context = gridContext();
		return context != null && LogicPermissions.checkConfigure(player, context, gridPos());
	}

	/** Adaptateur du filtre pour le menu (serveur) : lecture des fantômes, écriture par {@link #setFilterSlot}, jamais d'objet rendu. */
	public Container filterView() {
		return filterView;
	}

	// --- Demandes des assembleurs -----------------------------------------------------------------------

	/** Les demandes des assembleurs passent-elles (réglage) ? */
	public boolean requests() {
		return requests;
	}

	/** Laisse passer ou arrête les demandes des assembleurs ; vrai si le réglage change. */
	public boolean setRequests(boolean requests) {
		if (this.requests == requests) {
			return false;
		}
		this.requests = requests;
		setChanged();
		return true;
	}

	@Override
	public @Nullable ConveyorNetwork across(ConveyorNetwork from, Item item) {
		GridContext context = gridContext();
		if (!requests || !isWorking() || !filter.allows(item) || context == null || supplied.get(context.level().getGameTime()) <= 0.0) {
			return null;
		}
		return otherSide(from);
	}

	@Override
	public @Nullable ConveyorNetwork otherSide(ConveyorNetwork from) {
		GridContext context = gridContext();
		if (context == null || !isFunctional()) {
			return null;
		}
		BlockState state = getBlockState();
		ConveyorNetwork back = side(context, state, ConveyorSorterBlock.back(state));
		ConveyorNetwork front = side(context, state, ConveyorSorterBlock.front(state));
		if (back == null || front == null || back.sameAs(front)) {
			return null;
		}
		return back.sameAs(from) ? front : front.sameAs(from) ? back : null;
	}

	// --- Énergie ----------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.FACTORY;
	}

	/** 2 kW en service si le filtre laisse passer quelque chose, rien sinon. */
	@Override
	public double demand() {
		return isWorking() && !filter.blocksAll() ? BlockDefinitions.CONVEYOR_SORTER.powerMW() : 0.0;
	}

	/** Liste blanche vide : le trieur ne trie pas et ne demande jamais rien. */
	@Override
	public double maxDemand() {
		return filter.blocksAll() ? 0.0 : BlockDefinitions.CONVEYOR_SORTER.powerMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	// --- Tri --------------------------------------------------------------------------------------------

	@Override
	public void serverTick(GridContext context) {
		atRest = filter.blocksAll();
		if (--conveyorCooldown > 0) {
			return;
		}
		conveyorCooldown = BlockDefinitions.CONVEYOR_INTERVAL;
		outcome = cycle(context);
	}

	private Outcome cycle(GridContext context) {
		lastMoved = 0;
		if (!isWorking() || filter.blocksAll()) {
			return Outcome.NONE;
		}
		long now = context.level().getGameTime();
		double satisfaction = Math.min(1.0, supplied.get(now));
		BlockState state = getBlockState();
		ConveyorNetwork back = side(context, state, ConveyorSorterBlock.back(state));
		ConveyorNetwork front = side(context, state, ConveyorSorterBlock.front(state));
		Outcome obstacle = obstacle(context, state, satisfaction, back, front);
		if (obstacle != null) {
			return obstacle;
		}
		if (back == null || front == null) {
			return Outcome.UNLINKED; // déjà rendu par obstacle(), écrit pour l'analyse de nullité
		}
		int budget = Math.max(1, (int) Math.floor(BlockDefinitions.SORTER_ITEMS_PER_CYCLE * satisfaction));
		int room = front.sinkRoom(this);
		int ejectBudget = room == 0 ? 0 : Math.max(1, (int) Math.floor(room * satisfaction));
		ConveyorNetwork.MoveResult result = back.moveTo(front, filter::matches, budget, ejectBudget, BlockDefinitions.SORTER_MAX_REFUSALS, this,
			cursor);
		cursor = result.cursor();
		lastMoved = result.moved();
		if (result.moved() > 0) {
			movedTick = now;
			return Outcome.MOVED;
		}
		return switch (result.blockage()) {
			case NONE -> Outcome.IDLE;
			case FULL -> Outcome.FRONT_FULL;
			case NO_DESTINATION -> Outcome.NO_DESTINATION;
			case PACED -> Outcome.EJECT_PACED;
		};
	}

	/** Ce qui empêche de trier (énergie, port non relié, boucle), ou null : lu sans rien déplacer. */
	private @Nullable Outcome obstacle(GridContext context, BlockState state, double satisfaction, @Nullable ConveyorNetwork back,
		@Nullable ConveyorNetwork front) {
		if (satisfaction <= 0.0) {
			return Outcome.NO_POWER;
		}
		if (back == null || front == null) {
			return Outcome.UNLINKED;
		}
		BlockPos backPos = gridPos().relative(ConveyorSorterBlock.back(state));
		BlockPos frontPos = gridPos().relative(ConveyorSorterBlock.front(state));
		if (back.sameAs(front) || context.grid().ownConveyorNetwork(backPos) == context.grid().ownConveyorNetwork(frontPos)) {
			return Outcome.LOOP;
		}
		return null;
	}

	/**
	 * État avant le premier cycle qui suit un réglage (filtre ouvert, remise en marche, pose) : obstacles lus tout de suite, sans
	 * rien déplacer (la cadence d'un cycle par intervalle ne change pas), « rien à trier » sinon.
	 */
	private SorterStatus provisional() {
		GridContext context = gridContext();
		if (context == null || level == null || level.isClientSide()) {
			return SorterStatus.IDLE;
		}
		BlockState state = getBlockState();
		Outcome obstacle = obstacle(context, state, Math.min(1.0, supplied.get(level.getGameTime())),
			side(context, state, ConveyorSorterBlock.back(state)), side(context, state, ConveyorSorterBlock.front(state)));
		return obstacle == null ? SorterStatus.IDLE : statusOf(obstacle);
	}

	private static SorterStatus statusOf(Outcome outcome) {
		return switch (outcome) {
			case NO_POWER -> SorterStatus.NO_POWER;
			case UNLINKED -> SorterStatus.UNLINKED;
			case LOOP -> SorterStatus.LOOP;
			case NO_DESTINATION -> SorterStatus.NO_DESTINATION;
			case FRONT_FULL -> SorterStatus.FRONT_FULL;
			case EJECT_PACED -> SorterStatus.EJECT_PACED;
			case MOVED -> SorterStatus.SORTING;
			case NONE, IDLE -> SorterStatus.IDLE;
		};
	}

	/** Réseau du voisin relié au port {@code side}, ou null (rien de relié, voisin sans réseau). */
	private @Nullable ConveyorNetwork side(GridContext context, BlockState state, Direction side) {
		BlockPos neighbourPos = gridPos().relative(side);
		if (!context.isLoaded(neighbourPos) || !ConveyorConnectable.linked(state, side, context.getBlockState(neighbourPos))) {
			return null;
		}
		return context.grid().conveyorNetwork(neighbourPos);
	}

	/** Des objets sont-ils passés depuis moins de {@value #ACTIVE_TICKS} ticks ? */
	public boolean active() {
		return level != null && movedTick != NEVER && level.getGameTime() >= movedTick && level.getGameTime() - movedTick < ACTIVE_TICKS;
	}

	/** Objets passés au dernier cycle (tests). */
	public int lastMoved() {
		return lastMoved;
	}

	/**
	 * État du moment : réglages lus tout de suite, résultat du dernier cycle pour le reste ; avant le premier cycle qui suit un
	 * réglage, obstacles lus à la demande ({@link #provisional()}).
	 */
	public SorterStatus status() {
		if (!isFunctional()) {
			return SorterStatus.OUT_OF_SERVICE;
		}
		if (!isEnabled()) {
			return SorterStatus.OFF;
		}
		if (filter.blocksAll()) {
			return SorterStatus.EMPTY_FILTER;
		}
		if (active()) {
			return SorterStatus.SORTING;
		}
		return outcome == Outcome.NONE ? provisional() : statusOf(outcome);
	}

	@Override
	public Status statusDetail() {
		SorterStatus status = status();
		return new Status(status.key(), "", status.bad());
	}

	// --- Menu -------------------------------------------------------------------------------------------

	@Override
	public Component getDisplayName() {
		return Component.translatable(getBlockState().getBlock().getDescriptionId());
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new ConveyorSorterMenu(containerId, inventory, filterView, data, this);
	}

	// --- Réglage et actions -----------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return SCHEMA;
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		if (fieldId == FIELD_BLACKLIST) {
			return value instanceof ConfigValue.Num num && setBlacklist(num.value() != 0.0);
		}
		return fieldId == FIELD_REQUESTS && value instanceof ConfigValue.Bool bool && setRequests(bool.value());
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return switch (fieldId) {
			case FIELD_REQUESTS -> new ConfigValue.Bool(requests);
			case FIELD_BLACKLIST -> new ConfigValue.Num(filter.blacklist() ? 1 : 0);
			default -> null;
		};
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	/** Les {@value SorterFilter#SIZE} objets de la liste, chacun à sa place ; jamais de vrais objets ({@link SorterFilter}). */
	@Override
	public CopiedExtra copyExtra() {
		List<ItemStack> copied = IntStream.range(0, SorterFilter.SIZE).mapToObj(filter::get).toList();
		return (player, target) -> {
			boolean changed = false;
			for (int slot = 0; slot < SorterFilter.SIZE; slot++) {
				changed |= ((ConveyorSorterBlockEntity) target).setFilterSlot(slot, copied.get(slot));
			}
			return new CopiedExtra.Effect(changed, false);
		};
	}

	/** Un trieur qui ne laissait rien passer est éteint : allumé, il partirait aussitôt, peut-être vers un connecteur qui détruit. */
	@Override
	public void settingsPasted() {
		if (atRest && !filter.blocksAll()) {
			setEnabled(false);
		}
	}

	@Override
	public boolean refuses(String actionId) {
		return false;
	}

	/**
	 * Refuse un objet inconnu. Filtre plein : dit au joueur seulement ; pour un automatisme, jugé à l'exécution, car un programme peut
	 * vider le filtre puis le remplir dans le même lancement ({@code AutopilotActions}, IMP-2).
	 */
	@Override
	public boolean refuses(String actionId, Agent agent, ActionArg arg) {
		return filterRefusal(actionId, arg, agent instanceof Agent.PlayerAgent) != null;
	}

	@Override
	public boolean tellRefusal(String actionId, ServerPlayer player, ActionArg arg) {
		Component message = filterRefusal(actionId, arg, true);
		if (message == null) {
			return false;
		}
		player.sendOverlayMessage(message);
		return true;
	}

	private @Nullable Component filterRefusal(String actionId, ActionArg arg, boolean full) {
		boolean add = actionId.equals("filter_add");
		if (!add && !actionId.equals("filter_remove")) {
			return null;
		}
		Item item = arg instanceof ActionArg.Text text ? ItemOrder.item(text.value()) : null;
		if (item == null) {
			return Component.translatable("message.spacecraft.item.unknown", arg instanceof ActionArg.Text text ? text.value() : "");
		}
		return full && add && !filter.contains(item) && filter.firstFree() < 0 ? Component.translatable("message.spacecraft.sorter.filter_full") : null;
	}

	// --- Sauvegarde -------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		filter.load(input);
		requests = input.getBooleanOr(REQUESTS_KEY, true);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		filter.save(output);
		output.putBoolean(REQUESTS_KEY, requests);
	}

	/**
	 * Vue du filtre pour le menu : les fantômes se lisent comme des objets, ne se prennent jamais ; l'écriture passe par
	 * {@link #setFilterSlot} (le menu a vérifié le droit avant d'écrire).
	 */
	private final class FilterView implements Container {
		@Override
		public int getContainerSize() {
			return SorterFilter.SIZE;
		}

		@Override
		public boolean isEmpty() {
			return filter.isEmpty();
		}

		@Override
		public ItemStack getItem(int slot) {
			return filter.get(slot);
		}

		@Override
		public ItemStack removeItem(int slot, int count) {
			return ItemStack.EMPTY;
		}

		@Override
		public ItemStack removeItemNoUpdate(int slot) {
			return ItemStack.EMPTY;
		}

		@Override
		public void setItem(int slot, ItemStack stack) {
			setFilterSlot(slot, stack);
		}

		@Override
		public int getMaxStackSize() {
			return 1;
		}

		@Override
		public void setChanged() {
			ConveyorSorterBlockEntity.this.setChanged();
		}

		@Override
		public boolean stillValid(Player player) {
			return ConveyorSorterBlockEntity.this.stillValid(player);
		}

		@Override
		public boolean canPlaceItem(int slot, ItemStack stack) {
			return false;
		}

		@Override
		public boolean canTakeItem(Container into, int slot, ItemStack stack) {
			return false;
		}

		@Override
		public void clearContent() {
			clearFilter();
		}
	}
}
