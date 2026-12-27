package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import com.spacecraft.content.block.logic.EventControllerBlock;
import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.CopiedExtra;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModMenus;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Contrôleur d'événements (P9_DESIGN §6.4) : une propriété ({@link PropertyRegistry}, ou {@link GridProperties} pour la
 * cible « grille ») lue sur au plus {@value #MAX_TARGETS} cibles (blocs, groupes ou grille) de sa construction, comparée à
 * un seuil ({@code ≥} ou {@code ≤}), combinée par « au moins une » ou « toutes » ({@link EventCondition}). Évaluée toutes les
 * {@link LogicSettings#eventIntervalTicks} ticks, étalée par identifiant de bloc. Deux listes, sur fronts : « condition
 * remplie » et « condition levée ». Puissance 0,2 kW ; sans énergie, la condition retombe sans agir.
 *
 * <p>NBT : {@code property}, {@code comparator}, {@code threshold}, {@code combine}, {@code targets}, {@code active},
 * {@code on_met}, {@code on_cleared}.
 */
public class EventControllerBlockEntity extends LogicBlockEntity {
	public static final int LIST_MET = 0;
	public static final int LIST_CLEARED = 1;
	private static final String[] LIST_KEYS = {"on_met", "on_cleared"};
	public static final int MAX_TARGETS = 8;
	public static final String PROPERTY_KEY = "property";
	public static final String COMPARATOR_KEY = "comparator";
	public static final String THRESHOLD_KEY = "threshold";
	public static final String COMBINE_KEY = "combine";
	public static final String TARGETS_KEY = "targets";
	public static final String ACTIVE_KEY = "active";

	public static final int FIELD_PROPERTY = 16;
	public static final int FIELD_COMPARATOR = 17;
	public static final int FIELD_THRESHOLD = 18;
	public static final int FIELD_COMBINE = 19;
	/** Ajout d'une cible, texte {@code b:<identifiant hexadécimal>}, {@code g:<groupe>} ou {@code grid}. */
	public static final int FIELD_TARGET_ADD = 20;
	/** Retrait de la cible d'index donné. */
	public static final int FIELD_TARGET_REMOVE = 21;
	public static final double THRESHOLD_LIMIT = 1.0e9;
	/** La condition ; les cibles et les listes suivent hors du schéma (« ajouter » et « retirer une cible » sont des commandes). */
	private static final CopyableSettings COPYABLE = CopyableSettings.own(List.of(FIELD_PROPERTY, FIELD_COMPARATOR, FIELD_THRESHOLD, FIELD_COMBINE),
		"gui.spacecraft.event.targets", "gui.spacecraft.config.copy.actions");

	private String property = "";
	private EventCondition.Comparator comparator = EventCondition.Comparator.AT_LEAST;
	private double threshold;
	private EventCondition.Combine combine = EventCondition.Combine.ANY;
	private final List<ActionTarget> targets = new ArrayList<>();
	private boolean active;
	/** Dernières valeurs lues (écran). */
	private int lastCount;
	private double lastValue = Double.NaN;

	public EventControllerBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.EVENT_CONTROLLER, pos, state);
	}

	@Override
	protected String[] listKeys() {
		return LIST_KEYS;
	}

	@Override
	protected double powerMW() {
		return BlockDefinitions.EVENT_CONTROLLER.powerMW();
	}

	@Override
	protected MenuType<LogicBlockMenu> menuType() {
		return ModMenus.EVENT_CONTROLLER;
	}

	@Override
	public @Nullable String actionListLabel(int index) {
		return index == LIST_MET ? "gui.spacecraft.event.on_met" : "gui.spacecraft.event.on_cleared";
	}

	public boolean active() {
		return active;
	}

	public String property() {
		return property;
	}

	public List<ActionTarget> targets() {
		return List.copyOf(targets);
	}

	/** Réglage complet (commandes, tests) ; vrai si quelque chose a changé. */
	public boolean configureCondition(String property, EventCondition.Comparator comparator, double threshold, EventCondition.Combine combine) {
		String clean = ActionSlot.isValidId(property) ? property : "";
		double bounded = Double.isFinite(threshold) ? Math.clamp(threshold, -THRESHOLD_LIMIT, THRESHOLD_LIMIT) : 0.0;
		boolean changed = !clean.equals(this.property) || comparator != this.comparator || bounded != this.threshold || combine != this.combine;
		this.property = clean;
		this.comparator = comparator;
		this.threshold = bounded;
		this.combine = combine;
		if (changed) {
			setChanged();
		}
		return changed;
	}

	/** Ajoute une cible (sans doublon, {@value #MAX_TARGETS} au plus) ; vrai si elle a été ajoutée. */
	public boolean addTarget(ActionTarget target) {
		if (targets.size() >= MAX_TARGETS || targets.contains(target)
			|| target instanceof ActionTarget.BlockRef block && block.blockId() == 0L
			|| target instanceof ActionTarget.GroupRef group && group.name().isEmpty()) {
			return false;
		}
		targets.add(target);
		setChanged();
		return true;
	}

	public boolean removeTarget(int index) {
		if (index < 0 || index >= targets.size()) {
			return false;
		}
		targets.remove(index);
		setChanged();
		return true;
	}

	@Override
	public void serverTick(GridContext context) {
		int interval = Math.max(1, LogicSettings.eventIntervalTicks);
		if (Math.floorMod(context.level().getGameTime() + (blockId() & 0xFFFF), interval) != 0) {
			return;
		}
		boolean powered = isPowered();
		boolean met = powered && evaluate(context);
		if (met != active) {
			active = met;
			setChanged();
			showState(context, EventControllerBlock.ACTIVE, active);
			if (powered) {
				fire(context, active ? LIST_MET : LIST_CLEARED);
			}
		}
	}

	/**
	 * Lit la propriété sur les cibles de la construction et évalue la condition. Seules les cibles que le propriétaire du
	 * contrôleur peut commander sont lues (revue finale, B1 : rien sur le bien d'un tiers de la même construction).
	 */
	public boolean evaluate(GridContext context) {
		if (property.isEmpty() || targets.isEmpty() || !(context.level() instanceof ServerLevel level)) {
			lastCount = 0;
			lastValue = Double.NaN;
			return false;
		}
		Construct construct = ConstructResolver.resolve(context);
		TargetRights rights = new TargetRights(new Agent.BlockAgent(this), level);
		DoubleArrayList values = new DoubleArrayList(targets.size());
		for (ActionTarget target : targets) {
			switch (target) {
				case ActionTarget.BlockRef block -> {
					Construct.Located located = construct.find(block.blockId());
					if (located != null && rights.allows(located.context(), located.blockEntity())) {
						add(values, PropertyRegistry.read(located.blockEntity(), property));
					}
				}
				case ActionTarget.GroupRef group -> {
					for (Construct.Located located : construct.group(group.name())) {
						if (rights.allows(located.context(), located.blockEntity())) {
							add(values, PropertyRegistry.read(located.blockEntity(), property));
						}
					}
				}
				case ActionTarget.GridRef grid -> add(values, GridProperties.read(construct.root().context(), property));
			}
		}
		lastCount = values.size();
		lastValue = values.isEmpty() ? Double.NaN : values.getDouble(0);
		return EventCondition.evaluate(values.elements(), values.size(), comparator, threshold, combine);
	}

	private static void add(DoubleArrayList values, OptionalDouble value) {
		if (value.isPresent()) {
			values.add(value.getAsDouble());
		}
	}

	// --- Cibles en texte (réglage générique) ---------------------------------------------------------------

	/** Cible écrite en texte : {@code b:<hexadécimal>}, {@code g:<groupe>} ou {@code grid}. */
	public static String encode(ActionTarget target) {
		return switch (target) {
			case ActionTarget.BlockRef block -> "b:" + Long.toHexString(block.blockId());
			case ActionTarget.GroupRef group -> "g:" + group.name();
			case ActionTarget.GridRef grid -> "grid";
		};
	}

	/** Cible lue d'un texte ({@link #encode}), ou null s'il est invalide. */
	public static @Nullable ActionTarget decode(String text) {
		if (text.equals("grid")) {
			return ActionTarget.GridRef.INSTANCE;
		}
		if (text.startsWith("b:")) {
			try {
				long id = Long.parseUnsignedLong(text.substring(2), 16);
				return id == 0L ? null : new ActionTarget.BlockRef(id);
			} catch (NumberFormatException e) {
				return null;
			}
		}
		if (text.startsWith("g:")) {
			ActionTarget.GroupRef group = new ActionTarget.GroupRef(text.substring(2));
			return group.name().isEmpty() ? null : group;
		}
		return null;
	}

	// --- Configuration ---------------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return ConfigSchema.of(
			ConfigField.text(FIELD_PROPERTY, "gui.spacecraft.event.property", ActionSlot.MAX_ID),
			ConfigField.choice(FIELD_COMPARATOR, "gui.spacecraft.event.comparator", List.of("gui.spacecraft.event.at_least", "gui.spacecraft.event.at_most")),
			ConfigField.number(FIELD_THRESHOLD, "gui.spacecraft.event.threshold", -THRESHOLD_LIMIT, THRESHOLD_LIMIT, 0.0),
			ConfigField.choice(FIELD_COMBINE, "gui.spacecraft.event.combine", List.of("gui.spacecraft.event.any", "gui.spacecraft.event.all")),
			ConfigField.text(FIELD_TARGET_ADD, "gui.spacecraft.event.target_add", ConfigValue.MAX_TEXT),
			ConfigField.number(FIELD_TARGET_REMOVE, "gui.spacecraft.event.target_remove", 0, MAX_TARGETS - 1, 1));
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return switch (fieldId) {
			case FIELD_PROPERTY -> {
				String text = ((ConfigValue.Text) value).value().toLowerCase(Locale.ROOT);
				yield (text.isEmpty() || ActionSlot.isValidId(text)) && configureCondition(text, comparator, threshold, combine);
			}
			case FIELD_COMPARATOR -> configureCondition(property, EventCondition.Comparator.byIndex((int) ((ConfigValue.Num) value).value()), threshold, combine);
			case FIELD_THRESHOLD -> configureCondition(property, comparator, ((ConfigValue.Num) value).value(), combine);
			case FIELD_COMBINE -> configureCondition(property, comparator, threshold, EventCondition.Combine.byIndex((int) ((ConfigValue.Num) value).value()));
			case FIELD_TARGET_ADD -> {
				ActionTarget target = decode(((ConfigValue.Text) value).value());
				yield target != null && addTarget(target);
			}
			case FIELD_TARGET_REMOVE -> removeTarget((int) ((ConfigValue.Num) value).value());
			default -> false;
		};
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return switch (fieldId) {
			case FIELD_PROPERTY -> new ConfigValue.Text(property);
			case FIELD_COMPARATOR -> new ConfigValue.Num(comparator.ordinal());
			case FIELD_THRESHOLD -> new ConfigValue.Num(threshold);
			case FIELD_COMBINE -> new ConfigValue.Num(combine.ordinal());
			default -> null;
		};
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	@Override
	public @Nullable CopiedExtra copyExtra() {
		long self = blockId();
		List<ActionTarget> copied = targets();
		CopiedExtra lists = super.copyExtra();
		return (player, target) -> ((EventControllerBlockEntity) target).pasteTargets(player, self, copied).and(lists.pasteOn(player, target));
	}

	/**
	 * « Coller » des cibles, avec la règle des listes d'actions : absente de cette construction, une cible est gardée ; présente et hors
	 * des droits du joueur, elle est retirée, sauf si ce contrôleur l'avait déjà. La lecture revoit les droits à chaque évaluation ({@link #evaluate}).
	 */
	private CopiedExtra.Effect pasteTargets(ServerPlayer player, long copiedId, List<ActionTarget> copied) {
		GridContext context = gridContext();
		if (context == null) {
			return new CopiedExtra.Effect(false, true);
		}
		Construct construct = ConstructResolver.resolve(context);
		TargetRights rights = new TargetRights(new Agent.PlayerAgent(player), player.level());
		List<ActionTarget> pasted = new ArrayList<>();
		boolean refused = false;
		for (ActionTarget target : copied) {
			ActionTarget here = retarget(target, copiedId);
			if (!targets.contains(here) && !mayRead(construct, rights, here)) {
				refused = true;
			} else if (!pasted.contains(here)) {
				pasted.add(here);
			}
		}
		boolean changed = !pasted.equals(targets);
		if (changed) {
			targets.clear();
			targets.addAll(pasted);
			setChanged();
		}
		return new CopiedExtra.Effect(changed, refused);
	}

	private static boolean mayRead(Construct construct, TargetRights rights, ActionTarget target) {
		return switch (target) {
			case ActionTarget.GridRef grid -> rights.allowsGrid(construct.root().context());
			case ActionTarget.BlockRef block -> {
				Construct.Located located = construct.find(block.blockId());
				yield located == null || rights.allows(located.context(), located.blockEntity());
			}
			case ActionTarget.GroupRef group -> {
				List<Construct.Located> members = construct.group(group.name());
				yield members.isEmpty() || members.stream().anyMatch(located -> rights.allows(located.context(), located.blockEntity()));
			}
		};
	}

	/** Réglé par un collage : il part de l'état de sa nouvelle condition, sans jouer de liste ; la suivante partira au prochain front. */
	@Override
	public void settingsPasted() {
		GridContext context = gridContext();
		if (context != null) {
			active = isPowered() && evaluate(context);
			setChanged();
			showState(context, EventControllerBlock.ACTIVE, active);
		}
	}

	@Override
	protected void writeScreenState(CompoundTag tag) {
		tag.store(TARGETS_KEY, ActionTarget.CODEC.listOf(), List.copyOf(targets));
		tag.putBoolean(ACTIVE_KEY, active);
		tag.putInt("count", lastCount);
		if (Double.isFinite(lastValue)) {
			tag.putDouble("value", lastValue);
		}
		tag.putBoolean("powered", isPowered());
	}

	/** Cibles d'un état d'écran (client). */
	public static List<ActionTarget> readTargets(@Nullable CompoundTag custom) {
		return custom == null ? List.of() : custom.read(TARGETS_KEY, ActionTarget.CODEC.listOf()).orElse(List.of());
	}

	// --- NBT -------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		String raw = input.getStringOr(PROPERTY_KEY, "");
		property = ActionSlot.isValidId(raw) ? raw : "";
		comparator = input.read(COMPARATOR_KEY, EventCondition.Comparator.CODEC).orElse(EventCondition.Comparator.AT_LEAST);
		double read = input.getDoubleOr(THRESHOLD_KEY, 0.0);
		threshold = Double.isFinite(read) ? Math.clamp(read, -THRESHOLD_LIMIT, THRESHOLD_LIMIT) : 0.0;
		combine = input.read(COMBINE_KEY, EventCondition.Combine.CODEC).orElse(EventCondition.Combine.ANY);
		targets.clear();
		for (ActionTarget target : input.read(TARGETS_KEY, ActionList.lenientList(ActionTarget.CODEC)).orElse(List.of())) {
			if (targets.size() < MAX_TARGETS && !targets.contains(target)) {
				targets.add(target);
			}
		}
		active = input.getBooleanOr(ACTIVE_KEY, false);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (!property.isEmpty()) {
			output.putString(PROPERTY_KEY, property);
		}
		output.store(COMPARATOR_KEY, EventCondition.Comparator.CODEC, comparator);
		output.putDouble(THRESHOLD_KEY, threshold);
		output.store(COMBINE_KEY, EventCondition.Combine.CODEC, combine);
		if (!targets.isEmpty()) {
			output.store(TARGETS_KEY, Codec.list(ActionTarget.CODEC), List.copyOf(targets));
		}
		output.putBoolean(ACTIVE_KEY, active);
	}
}
