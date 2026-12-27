package com.spacecraft.logic;

import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.logic.SensorBlock;
import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Capteur (P9_DESIGN §6.3) : boîte locale de six étendues (1 à {@link LogicSettings#sensorMaxExtent} blocs) relatives à sa
 * face avant ({@link SensorBox}), filtres par catégorie, balayage toutes les {@link LogicSettings#sensorIntervalTicks} ticks
 * étalé par identifiant de bloc. Deux listes : à la détection (front montant) et à la perte (front descendant). Puissance
 * 2 kW ; non alimenté, il ne détecte plus rien (front descendant).
 *
 * <p>Balayage : boîte de grille → boîte monde conservatrice ({@code ShipTransform#toWorldAabb} à bord), entités du niveau
 * dans cette boîte, puis test exact du centre de chaque entité dans la boîte de grille ; vaisseaux par
 * {@code ShipManager#intersecting} (le sien exclu). Les faux joueurs et les spectateurs ne sont jamais détectés.
 *
 * <p>NBT : {@code extents} (6 entiers), {@code filters} (masque), {@code active}, {@code on_detect}, {@code on_lost},
 * {@code frame} (repère des étendues, {@value #FRAME} : celui de {@link FaceFrame}, face et roulis). Sans {@code frame}, le NBT
 * date d'avant le roulis (FACING_ROLL_DESIGN) : un capteur face vers le haut avait un autre repère, ses étendues sont converties
 * à la lecture ({@link SensorBox#fromLegacy}) pour garder la même boîte ; le NBT brut d'un vaisseau l'est dès son décodage
 * ({@link #upgradeLegacyTag}).
 */
public class SensorBlockEntity extends LogicBlockEntity {
	public static final int LIST_DETECT = 0;
	public static final int LIST_LOST = 1;
	private static final String[] LIST_KEYS = {"on_detect", "on_lost"};
	public static final String EXTENTS_KEY = "extents";
	public static final String FILTERS_KEY = "filters";
	public static final String ACTIVE_KEY = "active";
	/** Repère des étendues (absent : NBT d'avant le roulis). */
	public static final String FRAME_KEY = "frame";
	/** Repère actuel : celui de {@link FaceFrame} (modèle tourné par la face et le roulis). */
	public static final int FRAME = 1;

	/** Filtres (masque) : propriétaire ou équipage, autres joueurs, monstres, animaux, objets, vaisseaux, hors équipage seulement. */
	public static final int OWNER_CREW = 1;
	public static final int OTHER_PLAYERS = 1 << 1;
	public static final int MONSTERS = 1 << 2;
	public static final int ANIMALS = 1 << 3;
	public static final int ITEMS = 1 << 4;
	public static final int SHIPS = 1 << 5;
	/** Avec {@link #SHIPS} : seulement les vaisseaux d'un autre équipage. */
	public static final int SHIPS_FOREIGN = 1 << 6;
	public static final int FILTER_COUNT = 7;
	public static final int DEFAULT_FILTERS = OWNER_CREW | OTHER_PLAYERS;
	public static final int DEFAULT_EXTENT = 5;

	/** Étendues 16 à 21 (devant, derrière, gauche, droite, haut, bas), puis filtres 22 à 28 (booléens). */
	public static final int FIELD_EXTENT = 16;
	public static final int FIELD_FILTER = 22;
	/** Tous ses champs : étendues et filtres. */
	private static final CopyableSettings COPYABLE = CopyableSettings.own(
		IntStream.range(FIELD_EXTENT, FIELD_FILTER + FILTER_COUNT).boxed().toList(), "gui.spacecraft.config.copy.actions");

	private final int[] extents = new int[SensorBox.COUNT];
	private int filters = DEFAULT_FILTERS;
	private boolean active;
	/** Entités détectées au dernier balayage (écran). */
	private int detected;

	public SensorBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.SENSOR, pos, state);
		Arrays.fill(extents, DEFAULT_EXTENT);
	}

	@Override
	protected String[] listKeys() {
		return LIST_KEYS;
	}

	@Override
	protected double powerMW() {
		return BlockDefinitions.SENSOR.powerMW();
	}

	@Override
	protected MenuType<LogicBlockMenu> menuType() {
		return ModMenus.SENSOR;
	}

	@Override
	public @Nullable String actionListLabel(int index) {
		return index == LIST_DETECT ? "gui.spacecraft.sensor.on_detect" : "gui.spacecraft.sensor.on_lost";
	}

	public boolean active() {
		return active;
	}

	public int filters() {
		return filters;
	}

	public int extent(int index) {
		return extents[index];
	}

	/** Règle l'étendue {@code index} (bornée à [1, {@link LogicSettings#sensorMaxExtent}]) ; vrai si elle a changé. */
	public boolean setExtent(int index, int blocks) {
		int clamped = Math.clamp(blocks, 1, LogicSettings.sensorMaxExtent);
		if (extents[index] == clamped) {
			return false;
		}
		extents[index] = clamped;
		setChanged();
		return true;
	}

	public boolean setFilters(int mask) {
		int clean = mask & ((1 << FILTER_COUNT) - 1);
		if (clean == filters) {
			return false;
		}
		filters = clean;
		setChanged();
		return true;
	}

	/** Boîte de détection en coordonnées de grille. */
	public AABB localBox() {
		return SensorBox.localBox(gridPos(), FacingRollBlock.orientation(getBlockState()), extents);
	}

	@Override
	public void serverTick(GridContext context) {
		int interval = Math.max(1, LogicSettings.sensorIntervalTicks);
		long now = context.level().getGameTime();
		if (Math.floorMod(now + (blockId() & 0xFFFF), interval) != 0) {
			return;
		}
		boolean powered = isPowered();
		boolean detecting = powered && scan(context) > 0;
		if (detecting != active) {
			active = detecting;
			setChanged();
			showState(context, SensorBlock.ACTIVE, active);
			// Sans énergie, le capteur s'éteint sans agir : le prochain front montant viendra au retour du courant.
			if (powered) {
				fire(context, active ? LIST_DETECT : LIST_LOST);
			}
		}
	}

	/** Balaye la boîte ; renvoie le nombre de détections (entités et vaisseaux retenus par les filtres). */
	public int scan(GridContext context) {
		AABB local = localBox();
		ShipEntity ownShip = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
		AABB world = ownShip != null ? ownShip.getTransform().toWorldAabb(local) : local;
		UUID owner = GridOwners.ownerOf(context, this);
		String ownerName = GridOwners.ownerNameOf(context, this);
		int count = 0;
		if ((filters & ~(SHIPS | SHIPS_FOREIGN)) != 0) {
			List<Entity> entities = context.level().getEntities((Entity) null, world, entity -> accepts(entity, owner, ownerName, context));
			for (Entity entity : entities) {
				Vec3 center = entity.getBoundingBox().getCenter();
				Vec3 point = ownShip != null ? ownShip.getTransform().toLocal(center) : center;
				if (SensorBox.contains(local, point.x, point.y, point.z)) {
					count++;
				}
			}
		}
		if ((filters & SHIPS) != 0) {
			for (ShipEntity ship : ShipManager.get(context.level()).intersecting(world)) {
				if (ship == ownShip || ship.isRemoved()) {
					continue;
				}
				if ((filters & SHIPS_FOREIGN) != 0 && ownShip != null && ShipOwnership.sameCrew(ship, ownShip)) {
					continue;
				}
				if ((filters & SHIPS_FOREIGN) != 0 && ownShip == null && owner != null && owner.equals(ship.owner())) {
					continue;
				}
				count++;
			}
		}
		detected = count;
		return count;
	}

	private boolean accepts(Entity entity, @Nullable UUID owner, @Nullable String ownerName, GridContext context) {
		if (!entity.isAlive() || entity instanceof ShipEntity) {
			return false;
		}
		if (entity instanceof Player player) {
			if (player.isSpectator() || player instanceof FakePlayer) {
				return false;
			}
			boolean crew = Crew.isCrew(player, owner, ownerName, context.level());
			return (filters & (crew ? OWNER_CREW : OTHER_PLAYERS)) != 0;
		}
		if (entity instanceof Enemy) {
			return (filters & MONSTERS) != 0;
		}
		if (entity instanceof Animal) {
			return (filters & ANIMALS) != 0;
		}
		if (entity instanceof ItemEntity) {
			return (filters & ITEMS) != 0;
		}
		return false;
	}

	// --- Configuration ---------------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		ConfigField[] fields = new ConfigField[SensorBox.COUNT + FILTER_COUNT];
		for (int i = 0; i < SensorBox.COUNT; i++) {
			fields[i] = ConfigField.number(FIELD_EXTENT + i, "gui.spacecraft.sensor.extent." + i, 1, LogicSettings.sensorMaxExtent, 1);
		}
		for (int i = 0; i < FILTER_COUNT; i++) {
			fields[SensorBox.COUNT + i] = ConfigField.bool(FIELD_FILTER + i, "gui.spacecraft.sensor.filter." + i);
		}
		return ConfigSchema.of(fields);
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		if (fieldId >= FIELD_EXTENT && fieldId < FIELD_EXTENT + SensorBox.COUNT) {
			return setExtent(fieldId - FIELD_EXTENT, (int) Math.round(((ConfigValue.Num) value).value()));
		}
		if (fieldId >= FIELD_FILTER && fieldId < FIELD_FILTER + FILTER_COUNT) {
			int bit = 1 << (fieldId - FIELD_FILTER);
			return setFilters(((ConfigValue.Bool) value).value() ? filters | bit : filters & ~bit);
		}
		return false;
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		if (fieldId >= FIELD_EXTENT && fieldId < FIELD_EXTENT + SensorBox.COUNT) {
			return new ConfigValue.Num(extents[fieldId - FIELD_EXTENT]);
		}
		if (fieldId >= FIELD_FILTER && fieldId < FIELD_FILTER + FILTER_COUNT) {
			return new ConfigValue.Bool((filters & (1 << (fieldId - FIELD_FILTER))) != 0);
		}
		return null;
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	/** Réglé par un collage : il part de ce que voit sa nouvelle boîte, sans jouer de liste ; la suivante partira au prochain front. */
	@Override
	public void settingsPasted() {
		GridContext context = gridContext();
		if (context != null) {
			active = isPowered() && scan(context) > 0;
			setChanged();
			showState(context, SensorBlock.ACTIVE, active);
		}
	}

	@Override
	protected void writeScreenState(CompoundTag tag) {
		tag.putIntArray(EXTENTS_KEY, extents.clone());
		tag.putInt(FILTERS_KEY, filters);
		tag.putBoolean(ACTIVE_KEY, active);
		tag.putInt("detected", detected);
		tag.putBoolean("powered", isPowered());
	}

	// --- NBT -------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		int[] saved = input.getIntArray(EXTENTS_KEY).orElse(null);
		if (saved != null && input.getInt(FRAME_KEY).isEmpty()) {
			// NBT sans frame, lu tel quel : chunk d'avant le roulis, ou /setblock et /fill avec un NBT typé qui n'en donne pas (la
			// commande charge son NBT sans le fusionner) : converti, même boîte dans le repère actuel. Heuristique inévitable : un NBT
			// écrit pour le repère actuel sans frame est converti lui aussi (seule la face vers le haut change). Les données de block
			// entity d'un objet (TypedEntityData#loadInto) sont fusionnées avec saveCustomOnly, qui porte déjà frame : jamais
			// converties. Vaisseau : NBT brut mis à niveau au décodage du stockage (upgradeLegacyTag).
			saved = SensorBox.fromLegacy(SEBlock.facing(getBlockState()), saved);
		}
		for (int i = 0; i < SensorBox.COUNT; i++) {
			extents[i] = saved != null && i < saved.length ? Math.clamp(saved[i], 1, LogicSettings.sensorMaxExtent) : DEFAULT_EXTENT;
		}
		filters = input.getIntOr(FILTERS_KEY, DEFAULT_FILTERS) & ((1 << FILTER_COUNT) - 1);
		active = input.getBooleanOr(ACTIVE_KEY, false);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putIntArray(EXTENTS_KEY, extents.clone());
		output.putInt(FRAME_KEY, FRAME);
		output.putInt(FILTERS_KEY, filters);
		output.putBoolean(ACTIVE_KEY, active);
	}

	/**
	 * Mise à niveau d'un NBT brut de capteur (stockage d'un vaisseau, relu plus tard avec un état peut-être tourné) : sans
	 * {@code frame}, étendues converties pour l'état {@code state} où il a été sauvegardé ({@link SensorBox#fromLegacy}), puis
	 * {@code frame} posé. Vrai si le NBT a changé.
	 */
	public static boolean upgradeLegacyTag(BlockState state, CompoundTag tag) {
		if (tag.contains(FRAME_KEY)) {
			return false;
		}
		tag.getIntArray(EXTENTS_KEY).ifPresent(saved -> tag.putIntArray(EXTENTS_KEY, SensorBox.fromLegacy(SEBlock.facing(state), saved)));
		tag.putInt(FRAME_KEY, FRAME);
		return true;
	}
}
