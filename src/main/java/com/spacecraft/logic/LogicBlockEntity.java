package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopiedExtra;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Bloc logique du lot 2 (minuterie, capteur, contrôleur d'événements, panneau de boutons ; P9_DESIGN §6.2 à §6.5) :
 * consommateur {@link PowerPriority#UTILITY} de puissance fixe, réglable par le payload générique ({@link Configurable}),
 * porteur de listes d'actions ({@link ActionListHolder}) exécutées pour le propriétaire de sa grille
 * ({@link Agent.BlockAgent}), et doté de son écran propre ({@link LogicBlockMenu}). Il ne travaille qu'en marche,
 * fonctionnel (P4) et alimenté (satisfaction d'au moins 0,99 au dernier bilan).
 *
 * <p>NBT : une liste par clé de {@link #listKeys()} (codec {@link ActionList#CODEC}, tolérant), plus les champs propres.
 */
public abstract class LogicBlockEntity extends SEBlockEntity implements PowerConsumer, Configurable, ActionListHolder, MenuProvider {
	/** Clé de l'état d'écran propre : les listes d'actions. */
	public static final String LISTS = "lists";

	private final ActionList[] lists;
	private final SuppliedPower supplied = new SuppliedPower();

	protected LogicBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
		super(type, pos, state);
		lists = new ActionList[listKeys().length];
		Arrays.fill(lists, ActionList.EMPTY);
	}

	/** Clés NBT des listes, dans l'ordre des index. */
	protected abstract String[] listKeys();

	/** Puissance consommée en service (MW). */
	protected abstract double powerMW();

	/** Type de l'écran propre du bloc. */
	protected abstract MenuType<LogicBlockMenu> menuType();

	// --- Énergie ---------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	@Override
	public double demand() {
		return isWorking() ? powerMW() : 0.0;
	}

	@Override
	public double maxDemand() {
		return powerMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	/** En marche, fonctionnel et alimenté au dernier bilan. */
	public boolean isPowered() {
		return isWorking() && level != null && supplied.get(level.getGameTime()) >= 0.99;
	}

	// --- Listes d'actions ------------------------------------------------------------------------------

	@Override
	public int actionListCount() {
		return lists.length;
	}

	@Override
	public ActionList actionList(int index) {
		return lists[index];
	}

	@Override
	public void setActionList(int index, ActionList list) {
		if (!lists[index].equals(list)) {
			lists[index] = list;
			setChanged();
		}
	}

	/** « Copier » : les listes du moment, et l'identifiant de ce bloc pour reconnaître les actions qui le visent lui-même. */
	@Override
	public @Nullable CopiedExtra copyExtra() {
		long self = blockId();
		List<ActionList> copied = List.of(lists);
		return (player, target) -> ((LogicBlockEntity) target).pasteLists(player, self, copied);
	}

	/**
	 * « Coller » des listes d'actions, emplacement par emplacement, avec les contrôles de l'édition à la main
	 * ({@link ActionListService#validate}, droits du joueur qui colle) dans la construction de ce bloc. Une action que le joueur ne
	 * pourrait pas choisir ici (cible d'autrui, action inconnue, argument hors bornes) laisse son emplacement vide ; déjà en place
	 * au même emplacement, elle y reste. Une cible absente de cette construction est gardée : un groupe sert dès qu'il y existe, un bloc s'affiche comme une cible disparue. Aucun droit
	 * n'en vient, chaque exécution revoit la cible et les droits ({@link ActionService}). Une action du bloc copié sur lui-même
	 * (minuterie en boucle) vise ce bloc-ci.
	 */
	private CopiedExtra.Effect pasteLists(ServerPlayer player, long copiedId, List<ActionList> copied) {
		GridContext context = gridContext();
		if (context == null) {
			return new CopiedExtra.Effect(false, true);
		}
		Construct construct = ConstructResolver.resolve(context);
		TargetRights rights = new TargetRights(new Agent.PlayerAgent(player), player.level());
		boolean changed = false;
		boolean refused = false;
		for (int index = 0; index < lists.length; index++) {
			ActionList pasted = copied.get(index);
			for (int i = 0; i < ActionList.SIZE; i++) {
				ActionSlot slot = pasted.get(i).orElse(null);
				if (slot == null) {
					continue;
				}
				slot = slot.withTarget(retarget(slot.target(), copiedId));
				if (lists[index].get(i).filter(slot::equals).isPresent()) {
					// Déjà en place, peut-être par un coéquipier qui en a le droit : rien n'est donné, rien n'est revu.
					pasted = pasted.with(i, Optional.of(slot));
					continue;
				}
				boolean kept = switch (ActionListService.validate(construct, this, slot, rights)) {
					case CHANGED, MISSING_TARGET -> true;
					default -> false;
				};
				refused |= !kept;
				pasted = pasted.with(i, kept ? Optional.of(slot) : Optional.empty());
			}
			changed |= !pasted.equals(lists[index]);
			setActionList(index, pasted);
		}
		return new CopiedExtra.Effect(changed, refused);
	}

	/** Cible collée : ce bloc-ci à la place du bloc copié ({@code copiedId}), sinon la même. */
	protected ActionTarget retarget(ActionTarget target, long copiedId) {
		return target instanceof ActionTarget.BlockRef block && block.blockId() == copiedId ? new ActionTarget.BlockRef(blockId()) : target;
	}

	/**
	 * Exécute la liste {@code index} pour le propriétaire de la grille ; renvoie le nombre d'actions prises en compte. Barrière
	 * d'exception (audit 6.B5) : une action qui lève une exception est journalisée ({@link ActionService#failure}) et la liste
	 * s'arrête là, sans faire tomber le tick du serveur ({@link #listFailed}).
	 */
	protected int fire(GridContext context, int index) {
		try {
			return ActionService.performAll(context, new Agent.BlockAgent(this), lists[index]);
		} catch (RuntimeException e) {
			ActionService.failure(level instanceof net.minecraft.server.level.ServerLevel serverLevel ? serverLevel : null,
				"liste de " + getClass().getSimpleName() + " en " + gridPos().toShortString(), e);
			listFailed();
			return 0;
		}
	}

	/** Une liste de ce bloc a levé une exception (audit 6.B5) : rien par défaut ; la minuterie s'arrête, en erreur. */
	protected void listFailed() {
	}

	/** Écrit l'état visuel booléen {@code property} s'il change (rien sur un bloc sans cette propriété). */
	protected void showState(GridContext context, BooleanProperty property, boolean value) {
		BlockState state = getBlockState();
		if (state.hasProperty(property) && state.getValue(property) != value) {
			context.setBlockState(gridPos(), state.setValue(property, value), Block.UPDATE_CLIENTS);
		}
	}

	// --- Écran -----------------------------------------------------------------------------------------

	@Override
	public Component getDisplayName() {
		return terminalName();
	}

	@Override
	public @Nullable AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new LogicBlockMenu(menuType(), containerId, inventory, this);
	}

	/** État propre de l'écran : les listes, puis {@link #writeScreenState}. */
	@Override
	public final CompoundTag screenState() {
		CompoundTag tag = new CompoundTag();
		CompoundTag listsTag = new CompoundTag();
		String[] keys = listKeys();
		for (int i = 0; i < keys.length; i++) {
			listsTag.store(Integer.toString(i), ActionList.CODEC, lists[i]);
		}
		tag.put(LISTS, listsTag);
		writeScreenState(tag);
		return tag;
	}

	/** Champs propres de l'état d'écran (lecture seule côté client). */
	protected void writeScreenState(CompoundTag tag) {
	}

	/** Listes d'un état d'écran (client), {@code count} au plus. */
	public static ActionList[] readLists(@Nullable CompoundTag custom, int count) {
		ActionList[] result = new ActionList[count];
		Arrays.fill(result, ActionList.EMPTY);
		if (custom == null) {
			return result;
		}
		CompoundTag listsTag = custom.getCompoundOrEmpty(LISTS);
		for (int i = 0; i < count; i++) {
			result[i] = listsTag.read(Integer.toString(i), ActionList.CODEC).orElse(ActionList.EMPTY);
		}
		return result;
	}

	// --- NBT -------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		String[] keys = listKeys();
		for (int i = 0; i < keys.length; i++) {
			lists[i] = input.read(keys[i], ActionList.CODEC).orElse(ActionList.EMPTY);
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		String[] keys = listKeys();
		for (int i = 0; i < keys.length; i++) {
			if (!lists[i].isEmpty()) {
				output.store(keys[i], ActionList.CODEC, lists[i]);
			}
		}
	}
}
