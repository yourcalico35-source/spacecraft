package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.LogThrottle;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Projecteur (P9_DESIGN §9.4) : garde une <b>copie</b> du plan chargé (NBT {@code blueprint}, indépendante de la
 * bibliothèque : un plan supprimé reste projeté), un décalage (par axe dans ±{@link BlueprintSettings#maxOffset}, repère de
 * sa grille) et une rotation (une des 24, après l'alignement du projecteur d'ancre du plan). En marche, fonctionnel et
 * alimenté (10 kW, priorité {@link PowerPriority#UTILITY}), il projette : inscription à l'index du niveau
 * ({@link ProjectorIndex}, lu par les soudeuses et la synchronisation des clients), bilan plan ↔ réalité toutes les
 * {@link BlueprintSettings#compareIntervalTicks} ticks (étalé par bloc), état {@code active} de la face avant.
 *
 * <p>Plan à parties mobiles (P9_DESIGN §9.12) : chaque partie dont la tête est là est projetée dans la grille de cette tête
 * ({@link ProjectedParts}), avec les couches et le bilan du plan entier ; les autres attendent, et l'écran le dit.
 *
 * <p>Même code dans le monde et à bord (règle R1) : à bord, la projection est dans le repère local du vaisseau et le suit.
 * Couches montrées ({@link #layers}, P9_DESIGN §9.11) : communes à tous, changées par {@link ProjectionLayersService}, gardées d'une
 * grille à l'autre (assemblage, scission) tant que le haut de la grille reste le haut ({@link #rotated}).
 * Réglages par le payload générique ({@link Configurable}) depuis son écran ({@link ProjectorMenu}) ; propriété
 * {@code remaining} (blocs restants) pour la logique ; état détaillé au terminal ({@link StatusDetail}).
 */
public class ProjectorBlockEntity extends SEBlockEntity implements PowerConsumer, Configurable, MenuProvider, StatusDetail {
	public static final String BLUEPRINT_KEY = "blueprint";
	public static final String OFFSET_KEY = "offset";
	public static final String ROTATION_KEY = "rotation";
	public static final String LAYERS_KEY = "layers";
	/** Chargements refusés à un joueur en créatif, au journal : une rafale, puis une ligne de temps en temps. */
	private static final LogThrottle DENIED_LOG = LogThrottle.flood();

	public static final int FIELD_OFFSET_X = ConfigSchema.FIRST_BLOCK_FIELD;
	public static final int FIELD_OFFSET_Y = FIELD_OFFSET_X + 1;
	public static final int FIELD_OFFSET_Z = FIELD_OFFSET_X + 2;
	public static final int FIELD_ROTATION = FIELD_OFFSET_X + 3;
	/** Bouton « Retirer le plan » (vrai : la copie est effacée). */
	public static final int FIELD_CLEAR = FIELD_OFFSET_X + 4;
	/** Place du plan projeté ; jamais le plan lui-même (une copie protégée changerait de main) ni « Retirer le plan ». */
	private static final CopyableSettings COPYABLE = CopyableSettings.own(List.of(FIELD_OFFSET_X, FIELD_OFFSET_Y, FIELD_OFFSET_Z, FIELD_ROTATION));

	/** Clés de l'état d'écran propre. */
	public static final String PLAN_NAME = "plan_name";
	public static final String PLAN_AUTHOR = "plan_author";
	public static final String PLAN_BLOCKS = "plan_blocks";
	public static final String PLAN_ID = "plan_id";
	public static final String PROJECTING = "projecting";
	public static final String POWERED = "powered";
	public static final String REPORT = "report";
	/** Clé de la projection chez le client ({@link ProjectionSync}) : vaisseau porteur ou {@link ProjectionPayload#WORLD}, case de grille. */
	public static final String GRID_SHIP = "grid_ship";
	public static final String GRID_POS = "grid_pos";

	private @Nullable BlueprintData plan;
	private BlockPos offset = BlockPos.ZERO;
	private int rotation;
	/** Couches choisies, numéro tel quel : un plan tourné puis remis d'aplomb retrouve sa couche ({@link #layers} le borne). */
	private ProjectionLayers layers = ProjectionLayers.ALL;
	private final SuppliedPower supplied = new SuppliedPower();
	private final int phase;
	// Transitoire : projection placée (refaite quand le plan, le décalage, la rotation ou l'orientation changent), bilan.
	private @Nullable ProjectedPlan projection;
	private @Nullable Direction projectionFacing;
	private ProjectionLayers.@Nullable Filter shown;
	/** Parties mobiles du plan projeté (null : il n'en a pas). */
	private @Nullable ProjectedParts parts;
	/** Entrées de l'index, gardées d'un tick à l'autre ; null : à refaire. */
	private ProjectorIndex.@Nullable Entry mainEntry;
	private List<ProjectorIndex.Entry> partEntries = List.of();
	private List<ProjectorIndex.Head> heads = List.of();
	private ProjectionCompare.Report report = ProjectionCompare.Report.EMPTY;
	private boolean reportDirty = true;
	private boolean projecting;

	public ProjectorBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.PROJECTOR, pos, state);
		this.phase = Math.floorMod(Long.hashCode(pos.asLong()), 64);
	}

	// --- Plan ------------------------------------------------------------------------------------------------

	public @Nullable BlueprintData plan() {
		return plan;
	}

	/**
	 * Charge le plan référencé ({@link BlueprintResolver#resolve} : copie protégée de l'hôtel des ventes, sinon dépôt des plans
	 * reçus des clients, sinon bibliothèque du serveur) ; décalage et rotation remis à zéro. Renvoie le message pour le joueur ; introuvable, un joueur distant apprend qu'il peut le
	 * renvoyer depuis son PC.
	 *
	 * <p>Joueur en créatif : règle d'accès de {@code /blueprint print} ({@link BlueprintAccess}, P9_DESIGN §9.10) : en créatif, une
	 * référence se forge et le vaisseau projeté se construit sans rien payer. Plan d'autrui (envoi, bibliothèque) introuvable sauf
	 * pour un gestionnaire, copie protégée de l'hôtel des ventes refusée ; chaque refus d'accès au journal. En survie et en aventure,
	 * rien ne change (l'acheteur d'une copie protégée la charge comme avant).
	 */
	public Component load(ServerPlayer player, @Nullable BlueprintRef ref) {
		if (ref == null) {
			return Component.translatable("message.spacecraft.blueprint.not_found");
		}
		MinecraftServer server = player.level().getServer();
		Optional<BlueprintData> data;
		if (player.isCreative()) {
			BlueprintAccess.Resolution resolution = BlueprintAccess.resolve(player, BlueprintAccess.isManager(player), ref);
			switch (resolution) {
				case BlueprintAccess.Resolution.Found found -> data = Optional.of(found.data());
				case BlueprintAccess.Resolution.Protected ignored -> {
					denied(player, ref, "copie protégée de l'hôtel des ventes");
					return Component.translatable("message.spacecraft.blueprint.protected_creative");
				}
				case BlueprintAccess.Resolution.Hidden hidden -> {
					denied(player, ref, hidden.why());
					data = Optional.empty();
				}
				case BlueprintAccess.Resolution.Missing ignored -> data = Optional.empty();
				case BlueprintAccess.Resolution.Unreadable ignored -> data = Optional.empty();
			}
		} else {
			data = BlueprintResolver.resolve(server, ref.id());
		}
		if (data.isEmpty()) {
			return BlueprintCapture.sharesFolder(player) ? Component.translatable("message.spacecraft.blueprint.not_found")
				: Component.translatable("message.spacecraft.blueprint.not_found_remote", ref.name());
		}
		BlueprintSettings.Limits limits = BlueprintSettings.Limits.current();
		int blocks = data.get().totalBlockCount();
		if (blocks > limits.maxBlocks()) {
			return Component.translatable("message.spacecraft.blueprint.too_large", blocks, limits.maxBlocks());
		}
		int sections = data.get().totalSectionCount();
		if (sections > limits.maxSections()) {
			return Component.translatable("message.spacecraft.blueprint.too_spread", sections, limits.maxSections());
		}
		setPlan(data.get());
		return Component.translatable("message.spacecraft.blueprint.loaded", data.get().name(), blocks);
	}

	private static void denied(ServerPlayer player, BlueprintRef ref, String why) {
		DENIED_LOG.info(SpaceCraft.LOGGER, player.level().getServer().getTickCount(),
			"Chargement refusé à {} ({}) en créatif dans un projecteur : plan {} « {} » tenu en main ({})", player.getScoreboardName(),
			player.getUUID(), ref.id(), ref.name(), why);
	}

	/** Pose une copie du plan (null : retire le plan) ; décalage et rotation remis à zéro ; un autre plan montre toutes ses couches. */
	public void setPlan(@Nullable BlueprintData plan) {
		if (plan == null || this.plan == null || !plan.id().equals(this.plan.id())) {
			layers = ProjectionLayers.ALL;
		}
		this.plan = plan;
		this.offset = BlockPos.ZERO;
		this.rotation = 0;
		invalidate();
		if (plan == null) {
			ProjectorIndex.remove(this);
		}
		setChanged();
	}

	public BlockPos offset() {
		return offset;
	}

	/** Décalage (borné à ±{@link BlueprintSettings#maxOffset} par axe) ; vrai s'il a changé. */
	public boolean setOffset(BlockPos wanted) {
		int max = Math.max(0, BlueprintSettings.maxOffset);
		BlockPos clamped = new BlockPos(Mth.clamp(wanted.getX(), -max, max), Mth.clamp(wanted.getY(), -max, max), Mth.clamp(wanted.getZ(), -max, max));
		if (clamped.equals(offset)) {
			return false;
		}
		offset = clamped;
		invalidate();
		setChanged();
		return true;
	}

	/** Rang de la rotation choisie dans {@link AxisRotation#ALL}. */
	public int rotationIndex() {
		return rotation;
	}

	public boolean setRotationIndex(int index) {
		int clamped = Mth.clamp(index, 0, AxisRotation.ALL.size() - 1);
		if (clamped == rotation) {
			return false;
		}
		rotation = clamped;
		invalidate();
		setChanged();
		return true;
	}

	/** Couches montrées à tous et seules constructibles, numéro borné à celles de la projection. */
	public ProjectionLayers layers() {
		ProjectedPlan current = projection();
		return current == null ? ProjectionLayers.ALL : shown(current).layers();
	}

	/** Change les couches montrées (numéro borné), tout de suite pour les soudeuses ; vrai si elles ont changé. */
	public boolean setLayers(ProjectionLayers wanted) {
		ProjectedPlan current = projection();
		if (current == null) {
			return false;
		}
		ProjectionLayers clamped = wanted.clamped(current.layerCount());
		if (clamped.equals(shown(current).layers())) {
			return false;
		}
		layers = clamped;
		shown = null;
		mainEntry = null;
		if (projecting && level instanceof ServerLevel serverLevel && gridContext() instanceof GridContext context) {
			enlist(serverLevel, context, current);
		}
		setChanged();
		return true;
	}

	private ProjectionLayers.Filter shown(ProjectedPlan current) {
		if (shown == null) {
			shown = layers.clamped(current.layerCount()).filter(current);
		}
		return shown;
	}

	private void invalidate() {
		projection = null;
		shown = null;
		parts = null;
		mainEntry = null;
		partEntries = List.of();
		heads = List.of();
		reportDirty = true;
	}

	public Direction facing() {
		return SEBlock.facing(getBlockState());
	}

	/** Plan placé dans le repère de la grille, ou null sans plan. */
	public @Nullable ProjectedPlan projection() {
		BlueprintData current = plan;
		if (current == null) {
			return null;
		}
		Direction facing = facing();
		if (projection == null || projectionFacing != facing) {
			invalidate();
			projection = new ProjectedPlan(current, BlueprintTransform.of(gridPos(), facing, current.anchor(), current.anchorFacing(), offset,
				AxisRotation.byIndex(rotation)));
			projectionFacing = facing;
			parts = ProjectedParts.of(projection);
		}
		return projection;
	}

	/** Projette en ce moment (en marche, fonctionnel, plan chargé, alimenté au dernier bilan). */
	public boolean isProjecting() {
		return projecting;
	}

	/** Bilan de la dernière comparaison (vide sans projection). */
	public ProjectionCompare.Report report() {
		return report;
	}

	// --- Tick ------------------------------------------------------------------------------------------------

	@Override
	public void serverTick(GridContext context) {
		if (!(context.level() instanceof ServerLevel level)) {
			return;
		}
		long now = level.getGameTime();
		boolean wanted = isWorking() && plan != null;
		projecting = wanted && supplied.get(now) >= 0.99;
		showActive(context, projecting);
		ProjectedPlan current = projecting ? projection() : null;
		if (current == null) {
			ProjectorIndex.remove(this);
			if (mainEntry != null) {
				// Têtes oubliées à l'arrêt : elles seront cherchées de nouveau.
				invalidate();
			}
			if (report != ProjectionCompare.Report.EMPTY) {
				report = ProjectionCompare.Report.EMPTY;
			}
			reportDirty = true;
			return;
		}
		enlist(level, context, current);
		int interval = Math.max(1, BlueprintSettings.compareIntervalTicks);
		if (reportDirty || Math.floorMod(now + phase, interval) == 0) {
			// Budget de bilans du serveur (revue finale, I6) : au-delà, le bilan attend le tick suivant.
			if (ProjectionService.tryConsumeCompare(level, ProjectionService.compareCost(current) + (parts == null ? 0L : parts.compareCost()))) {
				report = compare(context, current);
				reportDirty = false;
			} else {
				reportDirty = true;
			}
		}
	}

	/** Cherche les têtes des parties mobiles et inscrit tout ce qui se projette ; une partie qui paraît ou disparaît refait le bilan. */
	private void enlist(ServerLevel level, GridContext context, ProjectedPlan current) {
		ShipEntity carrier = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
		boolean moved = parts != null && parts.resolve(level, carrier);
		reportDirty |= moved;
		if (moved || mainEntry == null || mainEntry.carrier() != carrier) {
			ProjectionLayers.Filter filter = shown(current);
			mainEntry = new ProjectorIndex.Entry(this, carrier, gridPos(), carrier, current, filter, null);
			partEntries = partEntries(carrier, filter.layers());
			heads = heads(filter.layers());
		}
		ProjectorIndex.update(level, mainEntry, partEntries, heads);
		if (moved) {
			ProjectionSync.partsChanged(mainEntry);
		}
	}

	/** Parties en attente dont la base a déjà une tête ({@link ProjectedParts#headed}). */
	int headedParts() {
		return parts == null ? 0 : parts.headed();
	}

	/** Têtes attendues que les couches montrent, chacune dans la projection qui porte sa base. */
	private List<ProjectorIndex.Head> heads(ProjectionLayers layers) {
		if (parts == null) {
			return List.of();
		}
		List<ProjectorIndex.Head> result = new ArrayList<>();
		for (int index = 1; index <= parts.count(); index++) {
			ProjectedPlan waiting = parts.headless(index);
			if (waiting == null) {
				continue;
			}
			BlueprintPart part = waiting.plan().parts().get(index - 1);
			BlockPos cell = waiting.transform().toGrid(part.head());
			ProjectedPlan.Cell planned = waiting.cellAt(cell);
			if (planned != null && layers.filter(waiting).cell(cell, planned)) {
				ProjectorIndex.Entry holder = part.parent() == 0 ? mainEntry : entry(part.parent());
				result.add(new ProjectorIndex.Head(holder, holder.projection().transform().toGrid(part.base()), cell, planned.planState()));
			}
		}
		return List.copyOf(result);
	}

	private ProjectorIndex.Entry entry(int part) {
		for (ProjectorIndex.Entry entry : partEntries) {
			if (entry.projection().index() == part) {
				return entry;
			}
		}
		throw new IllegalStateException("partie " + part + " non projetée");
	}

	private List<ProjectorIndex.Entry> partEntries(@Nullable ShipEntity carrier, ProjectionLayers layers) {
		if (parts == null) {
			return List.of();
		}
		List<ProjectorIndex.Entry> entries = new ArrayList<>();
		for (int index = 1; index <= parts.count(); index++) {
			ProjectedParts.Placed placed = parts.placed(index);
			if (placed != null) {
				entries.add(new ProjectorIndex.Entry(this, carrier, gridPos(), placed.ship(), placed.projection(), layers.filter(placed.projection()),
					placed.link()));
			}
		}
		return List.copyOf(entries);
	}

	/** Bilan de tout le plan : grille principale et parties mobiles, en attente comprises. */
	private ProjectionCompare.Report compare(GridContext context, ProjectedPlan current) {
		ProjectionCompare.Report main = ProjectionService.compare(context, current);
		return parts == null ? main : main.plus(parts.compare());
	}

	/** Recalcule le bilan tout de suite (tests, commandes). */
	public ProjectionCompare.Report refreshReport() {
		GridContext context = gridContext();
		ProjectedPlan current = projection();
		if (context != null && current != null) {
			if (parts != null && context.level() instanceof ServerLevel serverLevel) {
				parts.resolve(serverLevel, context.ship().orElse(null) instanceof ShipEntity ship ? ship : null);
				mainEntry = null;
			}
			report = compare(context, current);
			reportDirty = false;
		}
		return report;
	}

	private void showActive(GridContext context, boolean active) {
		BlockState state = getBlockState();
		if (state.hasProperty(ProjectorBlock.ACTIVE) && state.getValue(ProjectorBlock.ACTIVE) != active) {
			context.setBlockState(gridPos(), state.setValue(ProjectorBlock.ACTIVE, active), Block.UPDATE_CLIENTS);
		}
	}

	@Override
	public void setRemoved() {
		super.setRemoved();
		ProjectorIndex.remove(this);
	}

	// --- Énergie ---------------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	/** 10 kW tant qu'un plan est chargé et le projecteur en marche. */
	@Override
	public double demand() {
		return isWorking() && plan != null ? BlockDefinitions.PROJECTOR.powerMW() : 0.0;
	}

	/** Sans plan chargé, le projecteur ne demande jamais rien. */
	@Override
	public double maxDemand() {
		return plan == null ? 0.0 : BlockDefinitions.PROJECTOR.powerMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	// --- Configuration et écran ------------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		double max = Math.max(0, BlueprintSettings.maxOffset);
		return ConfigSchema.of(
			ConfigField.number(FIELD_OFFSET_X, "gui.spacecraft.projector.offset_x", -max, max, 1.0),
			ConfigField.number(FIELD_OFFSET_Y, "gui.spacecraft.projector.offset_y", -max, max, 1.0),
			ConfigField.number(FIELD_OFFSET_Z, "gui.spacecraft.projector.offset_z", -max, max, 1.0),
			ConfigField.number(FIELD_ROTATION, "gui.spacecraft.projector.rotation", 0.0, AxisRotation.ALL.size() - 1, 1.0),
			ConfigField.bool(FIELD_CLEAR, "gui.spacecraft.projector.clear"));
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		if (fieldId == FIELD_CLEAR) {
			if (value instanceof ConfigValue.Bool bool && bool.value() && plan != null) {
				setPlan(null);
				return true;
			}
			return false;
		}
		if (!(value instanceof ConfigValue.Num num) || plan == null) {
			return false;
		}
		int v = (int) Math.round(num.value());
		return switch (fieldId) {
			case FIELD_OFFSET_X -> setOffset(new BlockPos(v, offset.getY(), offset.getZ()));
			case FIELD_OFFSET_Y -> setOffset(new BlockPos(offset.getX(), v, offset.getZ()));
			case FIELD_OFFSET_Z -> setOffset(new BlockPos(offset.getX(), offset.getY(), v));
			case FIELD_ROTATION -> setRotationIndex(v);
			default -> false;
		};
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return switch (fieldId) {
			case FIELD_OFFSET_X -> new ConfigValue.Num(offset.getX());
			case FIELD_OFFSET_Y -> new ConfigValue.Num(offset.getY());
			case FIELD_OFFSET_Z -> new ConfigValue.Num(offset.getZ());
			case FIELD_ROTATION -> new ConfigValue.Num(rotation);
			case FIELD_CLEAR -> new ConfigValue.Bool(false);
			default -> null;
		};
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	/** Plan, état et bilan pour l'écran du projecteur (et la ligne d'état de l'écran générique). */
	@Override
	public CompoundTag screenState() {
		CompoundTag tag = new CompoundTag();
		Status detail = statusDetail();
		tag.putString(BlockConfigService.STATUS, detail.key());
		if (!detail.argument().isEmpty()) {
			tag.putString(BlockConfigService.STATUS_ARG, detail.argument());
		}
		if (detail.bad()) {
			tag.putBoolean(BlockConfigService.STATUS_BAD, true);
		}
		tag.putBoolean(PROJECTING, projecting);
		tag.putBoolean(POWERED, level != null && supplied.get(level.getGameTime()) >= 0.99);
		GridContext context = gridContext();
		if (context != null) {
			tag.putInt(GRID_SHIP, context.ship().orElse(null) instanceof ShipEntity ship ? ship.getId() : ProjectionPayload.WORLD);
			tag.putLong(GRID_POS, gridPos().asLong());
		}
		BlueprintData current = plan;
		if (current != null) {
			tag.putString(PLAN_NAME, current.name());
			tag.putString(PLAN_AUTHOR, current.authorName());
			tag.putInt(PLAN_BLOCKS, current.totalBlockCount());
			tag.putString(PLAN_ID, current.info().shortId());
			ProjectionCompare.Report r = report;
			CompoundTag counts = new CompoundTag();
			counts.putInt("total", r.total());
			counts.putInt("built", r.built());
			counts.putInt("weld", r.weld());
			counts.putInt("missing", r.missing());
			counts.putInt("floating", r.floating());
			counts.putInt("indicative", r.indicative());
			counts.putInt("conflicts", r.conflicts() + r.unrotatable());
			counts.putInt("unknown", r.unknown());
			counts.putInt("extras", r.extras());
			counts.putInt("waiting_parts", r.waitingParts());
			counts.putBoolean("extras_counted", r.extrasCounted());
			tag.put(REPORT, counts);
		}
		return tag;
	}

	/** Terminal et écran générique : sans plan, sans énergie, achevé, ou « n blocs restants ». */
	@Override
	public Status statusDetail() {
		if (plan == null) {
			return new Status("gui.spacecraft.projector.status.no_plan", "", false);
		}
		if (!projecting) {
			return isWorking() ? new Status("gui.spacecraft.projector.status.no_power", "", true) : Status.NONE;
		}
		if (report.complete() && report.total() > 0) {
			return new Status("gui.spacecraft.projector.status.complete", "", false);
		}
		return new Status("gui.spacecraft.projector.status.remaining", Integer.toString(report.remaining()), false);
	}

	@Override
	public Component getDisplayName() {
		return terminalName();
	}

	@Override
	public @Nullable AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new ProjectorMenu(containerId, inventory, this);
	}

	// --- NBT -------------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		// Copie relue partagée avec les autres instances vivantes du même plan (revue finale, I6).
		plan = input.read(BLUEPRINT_KEY, BlueprintData.CODEC).map(SharedPlans::intern).orElse(null);
		offset = input.read(OFFSET_KEY, BlockPos.CODEC).orElse(BlockPos.ZERO);
		rotation = Mth.clamp(input.getIntOr(ROTATION_KEY, 0), 0, AxisRotation.ALL.size() - 1);
		layers = input.read(LAYERS_KEY, ProjectionLayers.CODEC).orElse(ProjectionLayers.ALL);
		invalidate();
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (plan != null) {
			output.store(BLUEPRINT_KEY, BlueprintData.CODEC, plan);
		}
		if (!offset.equals(BlockPos.ZERO)) {
			output.store(OFFSET_KEY, BlockPos.CODEC, offset);
		}
		if (rotation != 0) {
			output.putInt(ROTATION_KEY, rotation);
		}
		if (!layers.equals(ProjectionLayers.ALL)) {
			output.store(LAYERS_KEY, ProjectionLayers.CODEC, layers);
		}
	}

	/**
	 * Copie de réglages sauvegardés d'un projecteur qui était orienté {@code facing}, décalage et rotation (axes de la grille) tournés par
	 * {@code grid} avec la grille : la projection reste sur la structure. Les couches, horizontales, sont gardées si le haut de la grille
	 * reste le haut ; basculées, elles ne désignent plus les mêmes blocs et toutes sont montrées. Sans plan, rien à tourner. Le plan, qui
	 * peut être gros, est partagé avec {@code data} et non recopié.
	 */
	public static CompoundTag rotated(CompoundTag data, Direction facing, AxisRotation grid) {
		CompoundTag blueprint = data.getCompound(BLUEPRINT_KEY).orElse(null);
		if (blueprint == null) {
			return data;
		}
		Direction anchorFacing = blueprint.read(BlueprintData.ANCHOR_FACING_KEY, Direction.CODEC).orElse(null);
		BlockPos offset = data.read(OFFSET_KEY, BlockPos.CODEC).orElse(BlockPos.ZERO);
		AxisRotation user = AxisRotation.byIndex(data.getIntOr(ROTATION_KEY, 0));
		CompoundTag turned = new CompoundTag();
		data.forEach(turned::put);
		turned.store(OFFSET_KEY, BlockPos.CODEC, grid.apply(offset.getX(), offset.getY(), offset.getZ()));
		turned.putInt(ROTATION_KEY, BlueprintTransform.turnedUserRotation(facing, anchorFacing, user, grid).index());
		if (grid.apply(Direction.UP) != Direction.UP) {
			turned.remove(LAYERS_KEY);
		}
		return turned;
	}
}
