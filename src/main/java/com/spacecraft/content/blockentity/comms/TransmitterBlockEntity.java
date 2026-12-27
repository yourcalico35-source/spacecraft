package com.spacecraft.content.blockentity.comms;

import com.mojang.serialization.Codec;
import com.spacecraft.content.block.comms.Transmitter;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.TransmitterMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.menu.v1.ExtendedMenuProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Émetteur GPS (balise, antenne ; P6B_DESIGN §7.2) : consommateur {@link PowerPriority#UTILITY} dont la demande suit la
 * portée ({@code TransmitterDefinition#powerMW}). Actif s'il est en marche, fonctionnel (P4) et pleinement alimenté au
 * dernier bilan. Toutes les 20 ticks (étalés), il note son état dans le {@link GpsRegistry}.
 *
 * <p>Libellé : à bord, le nom du vaisseau (nom personnalisé vanilla de l'entité, conservé par les transitions), sinon
 * « Vaisseau » et les 4 premiers caractères de l'UUID ; dans le monde, le nom de l'émetteur, sinon « Station ». Le menu
 * modifie le nom de l'émetteur dans le monde, celui du vaisseau à bord.
 *
 * <p>Sa portée est aussi un champ de l'écran générique ({@link Configurable}), et se copie d'un émetteur à l'autre du même type.
 */
public class TransmitterBlockEntity extends SEBlockEntity implements PowerConsumer, Configurable, ExtendedMenuProvider<TransmitterMenu.Opening> {
	/** Portée (m, au pas de {@value BlockDefinitions#TRANSMITTER_RANGE_STEP}). */
	public static final int FIELD_RANGE = ConfigSchema.FIRST_BLOCK_FIELD;
	/** La portée seule : le nom est l'identité de l'émetteur, ou celle du vaisseau. */
	private static final CopyableSettings COPYABLE = CopyableSettings.own(List.of(FIELD_RANGE));
	/** Ancien nom propre de l'émetteur (avant l'unification avec le nom commun du bloc), relu une fois puis abandonné. */
	private static final String LEGACY_NAME_KEY = "name";
	private static final String RANGE_KEY = "range";
	private static final String LAST_POWERED_KEY = "last_powered";
	private static final int REGISTRY_INTERVAL = 20;

	private int range;
	private boolean active;
	private final SuppliedPower supplied = new SuppliedPower();
	/**
	 * Alimentée au dernier bilan du réseau, quel que soit son âge (revue du lot 6B, BL-1) : état figé d'une station chargée sans
	 * simulation, enregistré pour qu'une station rechargée ainsi garde celui d'avant son déchargement.
	 */
	private boolean lastPowered;
	/**
	 * {@link #lastPowered} connu ? Faux pour une sauvegarde d'avant le lot 6B, sans la clé (revue du lot 7 : inconnu, pas éteint) ; la
	 * jointure d'une station figée résout alors son réseau une fois ({@code RemotePreload}).
	 */
	private boolean lastPoweredKnown = true;
	/** Réglage changé : le registre est mis à jour au prochain tick, sans attendre l'intervalle. */
	private boolean registryDirty = true;

	private final ContainerData data = new ContainerData() {
		@Override
		public int get(int index) {
			return switch (index) {
				case TransmitterMenu.DATA_RANGE -> range;
				case TransmitterMenu.DATA_ENABLED -> isEnabled() ? 1 : 0;
				case TransmitterMenu.DATA_ACTIVE -> active ? 1 : 0;
				case TransmitterMenu.DATA_DEMAND -> (int) Math.round(kind().definition().powerMW(range) * 10000.0);
				default -> 0;
			};
		}

		@Override
		public void set(int index, int value) {
		}

		@Override
		public int getCount() {
			return TransmitterMenu.DATA_COUNT;
		}
	};

	public TransmitterBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.TRANSMITTER, pos, state);
		this.range = kind().definition().defaultRange();
	}

	public TransmitterKind kind() {
		return getBlockState().getBlock() instanceof Transmitter block ? block.kind() : TransmitterKind.BEACON;
	}

	// --- Énergie --------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	@Override
	public double demand() {
		return isWorking() ? kind().definition().powerMW(range) : 0.0;
	}

	@Override
	public double maxDemand() {
		return kind().definition().powerMW(range);
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
			boolean powered = demand() > 0.0 && satisfaction >= 0.99;
			if (powered != lastPowered || !lastPoweredKnown) {
				lastPowered = powered;
				lastPoweredKnown = true;
				markChangedWithoutTicket();
			}
		}
	}

	// --- Registre -------------------------------------------------------------------------------------

	@Override
	public void serverTick(GridContext context) {
		long now = context.level().getGameTime();
		boolean wasActive = active;
		active = isWorking() && supplied.get(now) >= 0.99;
		if (active != wasActive || registryDirty || (now + (gridPos().hashCode() & 0xFFFF)) % REGISTRY_INTERVAL == 0) {
			registryDirty = false;
			publish(context, now);
		}
	}

	private void publish(GridContext context, long now) {
		if (!(context.level() instanceof ServerLevel level)) {
			return;
		}
		ShipEntity ship = context.ship().orElse(null) instanceof ShipEntity s ? s : null;
		String label = label(ship);
		Vec3 position = context.toWorld(Vec3.atCenterOf(gridPos()));
		GpsEntry entry = new GpsEntry(ship != null ? Optional.of(ship.getUUID()) : Optional.empty(), level.dimension(), gridPos(), kind(),
			label, range, active, position, now);
		GpsRegistry registry = GpsRegistry.get(level.getServer());
		registry.update(entry);
		if (ship == null) {
			// Propriétaire d'une station, retenu pour la lister hors zone (lot 6B : droits sans charger ses chunks), enregistré avec le
			// registre (revue du lot 6B, I-7) ; avec l'antenne qui représente la station (M-b : une ligne par station hors zone).
			registry.noteStationOwner(entry.key(), placer(), placerName(), representative(context));
		}
	}

	/**
	 * Poseur changé ({@code /spacecraft owner}, transfert) : le registre GPS retient tout de suite le nouveau poseur d'une station déjà
	 * publiée (revue du lot 6B, I-7), avec l'antenne qui la représente déjà retenue. Sans lire la grille : la relire ici la
	 * construirait avant la fin de la pose (blocs voisins posés juste après) ; la pose, elle, est publiée au prochain tick.
	 */
	@Override
	protected void onPlacerSet() {
		if (isHosted() || !(level instanceof ServerLevel serverLevel)) {
			return;
		}
		GpsRegistry registry = GpsRegistry.get(serverLevel.getServer());
		GpsEntry.Key key = GpsEntry.Key.world(serverLevel.dimension(), worldPosition);
		if (registry.get(key) != null) {
			GpsRegistry.StationOwner known = registry.stationOwner(key);
			registry.noteStationOwner(key, placer(), placerName(), known == null ? null : known.station());
		}
	}

	/**
	 * Antenne qui représente la station de cette antenne (revue du lot 6B, M-b) : la plus petite position (x, puis y, puis z) des antennes
	 * de sa grille. Deux antennes d'une même station hors zone donnent ainsi une seule ligne de la liste des caméras.
	 */
	private BlockPos representative(GridContext context) {
		BlockPos best = gridPos();
		for (SEBlockEntity blockEntity : context.grid().blockEntities()) {
			if (blockEntity instanceof TransmitterBlockEntity other && other != this && other.kind() == TransmitterKind.ANTENNA
				&& !other.isRemoved() && compare(other.gridPos(), best) < 0) {
				best = other.gridPos();
			}
		}
		return best.immutable();
	}

	private static int compare(BlockPos a, BlockPos b) {
		if (a.getX() != b.getX()) {
			return Integer.compare(a.getX(), b.getX());
		}
		if (a.getY() != b.getY()) {
			return Integer.compare(a.getY(), b.getY());
		}
		return Integer.compare(a.getZ(), b.getZ());
	}

	/** Bloc cassé ou remplacé : l'émetteur quitte le registre (un déchargement le garde). */
	@Override
	public void onBlockRemoved() {
		GridContext context = gridContext();
		if (context == null || !(context.level() instanceof ServerLevel level)) {
			return;
		}
		GpsEntry.Key key = context.ship().orElse(null) instanceof ShipEntity ship ? GpsEntry.Key.onShip(ship.getUUID(), gridPos())
			: GpsEntry.Key.world(level.dimension(), gridPos());
		GpsRegistry.get(level.getServer()).remove(key);
	}

	/**
	 * Texte du point GPS : une antenne à bord diffuse le nom du vaisseau (comme dans SE), à défaut le sien ; une balise diffuse
	 * son propre nom, à défaut celui du vaisseau qui la porte.
	 */
	private String label(@Nullable ShipEntity ship) {
		String own = customName();
		String shipName = ship == null ? "" : Optional.ofNullable(ship.getCustomName()).map(Component::getString).orElse("");
		if (namesShip(ship)) {
			return shipName.isEmpty() ? own : shipName;
		}
		return own.isEmpty() ? shipName : own;
	}

	/** Le champ « nom » de l'écran renomme le vaisseau : antenne à bord seulement. */
	private boolean namesShip(@Nullable ShipEntity ship) {
		return ship != null && kind() == TransmitterKind.ANTENNA;
	}

	// --- Réglages -------------------------------------------------------------------------------------

	/**
	 * Réglages reçus du menu (déjà validés : menu ouvert et valide) : nom filtré ({@link GpsNames}) ; c'est le nom du bloc
	 * (celui du terminal et de l'écran générique), sauf pour une antenne à bord, qui renomme le vaisseau (vide : nom
	 * retiré) ; portée bornée au type et arrondie au pas de 50 m.
	 */
	public void configure(@Nullable ServerPlayer player, String rawName, int range, boolean enabled) {
		String clean = GpsNames.sanitize(rawName);
		GridContext context = gridContext();
		ShipEntity ship = context != null && context.ship().orElse(null) instanceof ShipEntity s ? s : null;
		if (namesShip(ship)) {
			ship.setCustomName(clean.isEmpty() ? null : Component.literal(clean));
			if (ship.level() instanceof ServerLevel level) {
				ShipRegistry.get(level.getServer()).update(ship);
			}
		} else {
			setCustomName(clean);
		}
		this.range = kind().clampRange(range);
		setEnabled(enabled);
		registryDirty = true;
		setChanged();
	}

	@Override
	public ConfigSchema schema() {
		return ConfigSchema.of(ConfigField.number(FIELD_RANGE, "gui.spacecraft.gps.range_m", BlockDefinitions.TRANSMITTER_RANGE_STEP,
			kind().definition().maxRange(), BlockDefinitions.TRANSMITTER_RANGE_STEP));
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		if (fieldId != FIELD_RANGE || !(value instanceof ConfigValue.Num num)) {
			return false;
		}
		int wanted = kind().clampRange((int) Math.round(num.value()));
		if (wanted == range) {
			return false;
		}
		range = wanted;
		registryDirty = true;
		setChanged();
		return true;
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return fieldId == FIELD_RANGE ? new ConfigValue.Num(range) : null;
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	/** Marche/arrêt commun (P9, lot S) : le registre GPS suit au prochain tick. */
	@Override
	protected void onEnabledChanged() {
		registryDirty = true;
	}

	/** Nom propre de l'émetteur : le nom commun du bloc. */
	public String name() {
		return customName();
	}

	public int range() {
		return range;
	}

	/**
	 * Active au dernier tick du bloc (en marche, fonctionnelle, alimentée) : l'état publié au registre GPS. Dans un chunk chargé sans
	 * simulation, le bloc ne tique pas : c'est son dernier état connu (vaisseau figé).
	 */
	public boolean isActive() {
		return active;
	}

	/**
	 * Active à cet instant : en marche, fonctionnelle et alimentée au dernier bilan du réseau, relu sans attendre le tick du bloc
	 * (REMOTE_CONTROL_DESIGN, lot 6B). Une station dans un chunk chargé sans simulation est figée (revue du lot 6B, BL-1 : son réseau
	 * n'est plus résolu, ses blocs ne tiquent pas) : son dernier état résolu, enregistré avec le bloc, relu sans rien consommer. Revue du
	 * lot 7 : aussi au tick où la simulation reprend, avant la première résolution (bilan d'avant le gel : ni de ce tick ni du précédent),
	 * tant que le bloc a sa grille.
	 */
	public boolean isActiveNow() {
		if (!isWorking() || level == null) {
			return false;
		}
		long now = level.getGameTime();
		if (unsimulatedInWorld() || !isHosted() && !supplied.valid(now) && gridContext() != null) {
			return lastPowered;
		}
		return supplied.get(now) >= 0.99;
	}

	/** Dernier état d'alimentation connu (faux : sauvegarde d'avant le lot 6B, jamais résolue depuis ; revue du lot 7). */
	public boolean lastPoweredKnown() {
		return lastPoweredKnown;
	}

	@Override
	public Component getDisplayName() {
		return Component.translatable(getBlockState().getBlock().getDescriptionId());
	}

	@Override
	public TransmitterMenu.Opening getScreenOpeningData(ServerPlayer player) {
		GridContext context = gridContext();
		ShipEntity ship = context != null && context.ship().orElse(null) instanceof ShipEntity s ? s : null;
		boolean namesShip = namesShip(ship);
		String shown = namesShip ? Optional.ofNullable(ship.getCustomName()).map(Component::getString).orElse("") : customName();
		return new TransmitterMenu.Opening(kind(), shown, namesShip);
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new TransmitterMenu(containerId, inventory, getScreenOpeningData((ServerPlayer) player), data, this);
	}

	// --- Sauvegarde -----------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		// Ancien nom propre : repris comme nom du bloc s'il n'en a pas (sauvegardes d'avant l'unification).
		String legacy = GpsNames.sanitize(input.getStringOr(LEGACY_NAME_KEY, ""));
		if (customName().isEmpty() && !legacy.isEmpty()) {
			setCustomName(legacy);
		}
		range = kind().clampRange(input.getIntOr(RANGE_KEY, kind().definition().defaultRange()));
		Optional<Boolean> powered = input.read(LAST_POWERED_KEY, Codec.BOOL);
		lastPowered = powered.orElse(false);
		lastPoweredKnown = powered.isPresent();
		registryDirty = true;
	}

	/** {@code enabled} est écrit et relu par {@code SEBlockEntity} (même clé qu'avant le lot S). */
	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putInt(RANGE_KEY, range);
		// Toujours écrit (revue du lot 7) : absent, il est inconnu (sauvegarde d'avant le lot 6B).
		if (lastPoweredKnown) {
			output.putBoolean(LAST_POWERED_KEY, lastPowered);
		}
	}
}
