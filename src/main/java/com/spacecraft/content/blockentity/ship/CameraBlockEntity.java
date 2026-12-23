package com.spacecraft.content.blockentity.ship;

import com.mojang.serialization.Codec;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logic.CameraBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.ActionGate;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.remote.camera.CameraActions;
import com.spacecraft.remote.camera.CameraSettings;
import com.spacecraft.remote.camera.ScanCharge;
import com.spacecraft.remote.camera.ScanResult;
import com.spacecraft.remote.camera.TargetLock;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Caméra (REMOTE_CONTROL_DESIGN, D9), sur le modèle des blocs logiques : consommateur {@link PowerPriority#UTILITY} de
 * {@link BlockDefinitions#CAMERA} en service, marche/arrêt commun (une caméra éteinte ne recharge pas son balayage et n'ouvre pas de
 * vue) et écran propre au clic ({@link ModMenus#CAMERA}). Actions et propriétés (vue, balayage et verrouillage du GS, lot 8) :
 * {@link CameraActions}, refus du moment par {@link ActionGate}.
 *
 * <p>Lot 6 :
 * <ul>
 *   <li><b>charge de balayage</b> ({@link ScanCharge}) : +2 000 m/s tant que la caméra marche (allumée, fonctionnelle, alimentée),
 *       avancée à chaque résolution du réseau de sa grille ({@link #onPowerSupplied}), plafonnée par {@code cameras.max_scan_range} ;</li>
 *   <li><b>dernier résultat</b> ({@link ScanResult}) d'un balayage ({@code CameraScan}) ;</li>
 *   <li><b>verrou</b> ({@link TargetLock}) pris depuis cette caméra (propriété GS {@code locked} au lot 8), perdu à l'expiration ou
 *       quand la cible part ({@link #lock(ServerLevel, long)}).</li>
 * </ul>
 * NBT léger : la charge, le dernier résultat et le verrou. Écran ({@link Configurable}, sans champ propre) : nom et marche/arrêt de
 * l'écran générique, plus la charge et le dernier balayage ({@link #screenState}).
 */
public class CameraBlockEntity extends SEBlockEntity implements PowerConsumer, MenuProvider, Configurable, ActionGate {
	public static final String CHARGE_KEY = "scan_charge";
	public static final String LAST_SCAN_KEY = "last_scan";
	public static final String LOCK_KEY = "lock";
	public static final String LAST_POWERED_KEY = "last_powered";

	// --- État propre de l'écran (BlockConfigService.CUSTOM) ---------------------------------------------
	public static final String SCREEN_CHARGE = "charge";
	public static final String SCREEN_MAX = "max";
	public static final String SCREEN_KIND = "scan_kind";
	public static final String SCREEN_DISTANCE = "scan_distance";
	public static final String SCREEN_RANGE = "scan_range";
	public static final String SCREEN_AGE = "scan_age";
	public static final String SCREEN_UNLOADED = "scan_unloaded";
	public static final String SCREEN_LOCKED = "locked";
	public static final String SCREEN_LOCK_LEFT = "lock_left";

	private final SuppliedPower supplied = new SuppliedPower();
	private ScanCharge charge = new ScanCharge();
	private ScanResult lastScan = ScanResult.NONE;
	private @Nullable TargetLock lock;
	/** Tick du dernier balayage (plafond d'un balayage par caméra et par tick). Transitoire. */
	private long lastScanTick = Long.MIN_VALUE;
	/**
	 * Alimentée au dernier bilan du réseau, quel que soit son âge (vaisseau ou station figés, lot 6B ; revue du lot 6B, BL-1). Enregistrée :
	 * une station rechargée sans simulation garde l'état d'avant son déchargement.
	 */
	private boolean lastPowered;
	/** {@link #lastPowered} connu ? Faux pour une sauvegarde d'avant le lot 6B (revue du lot 7 : inconnu, pas éteint). */
	private boolean lastPoweredKnown = true;

	public CameraBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.CAMERA, pos, state);
	}

	// --- Énergie et charge -----------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	@Override
	public double demand() {
		return isWorking() ? BlockDefinitions.CAMERA.powerMW() : 0.0;
	}

	@Override
	public double maxDemand() {
		return BlockDefinitions.CAMERA.powerMW();
	}

	/** Résolution du réseau de la grille (une fois par tick) : énergie reçue notée, puis un pas de recharge si la caméra marche. */
	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			long gameTime = level.getGameTime();
			boolean working = demand() > 0.0 && satisfaction >= 0.99;
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, gameTime);
			if (working != lastPowered || !lastPoweredKnown) {
				lastPowered = working;
				lastPoweredKnown = true;
				markChangedWithoutTicket();
			}
			charge.tick(gameTime, working, CameraSettings.maxScanRange());
		}
	}

	/**
	 * En marche, fonctionnelle et alimentée au dernier bilan (satisfaction d'au moins 0,99). Sur une station dans un chunk qui ne simule
	 * pas ses blocs (grille figée, revue du lot 6B, BL-1), le dernier état résolu, relu sans rien consommer ; de même au tick où la
	 * simulation reprend, avant la première résolution, tant que le bloc a sa grille (revue du lot 7).
	 */
	public boolean isPowered() {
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

	/**
	 * En marche, fonctionnelle et alimentée au dernier bilan du réseau, même ancien (REMOTE_CONTROL_DESIGN, lot 6B) : un vaisseau chargé
	 * sans simulation ne résout plus son réseau, sa caméra garde son dernier état pour une vue liée.
	 */
	public boolean wasPowered() {
		return isWorking() && lastPowered;
	}

	/** Charge de balayage disponible (m), bornée par le plafond du serveur. */
	public double scanCharge() {
		return charge.available(CameraSettings.maxScanRange());
	}

	/** Charge de balayage, consommée par {@code CameraScan}. */
	public ScanCharge charge() {
		return charge;
	}

	/** Pose la charge de balayage (m) : GameTests et commandes d'administration ; bornée au plafond à la lecture. */
	public void setScanCharge(double meters) {
		charge = new ScanCharge(meters);
		// Revue du lot 7 : une caméra d'une station figée ne garde pas ses chunks chargés pour une charge ou un balayage.
		markChangedWithoutTicket();
	}

	// --- Balayage ---------------------------------------------------------------------------------------

	/** Tick du dernier balayage, ou {@link Long#MIN_VALUE}. */
	public long lastScanTick() {
		return lastScanTick;
	}

	/** Balayage fait au tick {@code gameTime} (plafond par caméra). */
	public void markScanned(long gameTime) {
		lastScanTick = gameTime;
	}

	public ScanResult lastScan() {
		return lastScan;
	}

	public void setLastScan(ScanResult result) {
		lastScan = result;
		markChangedWithoutTicket();
	}

	/** Repère de la caméra dans sa grille (orientation d'empreinte, roulis compris). */
	public ShapeOrientation orientation() {
		return CameraBlock.frame(getBlockState());
	}

	/** Œil de la caméra (origine du balayage) dans le repère de sa grille. */
	public Vec3 eyeLocal() {
		Vector3d eye = CameraBlock.eyeLocal(gridPos(), orientation(), new Vector3d());
		return new Vec3(eye.x, eye.y, eye.z);
	}

	/** Œil de la caméra dans le monde (pose serveur de son vaisseau), ou null sans grille. */
	public @Nullable Vec3 eyeWorld() {
		GridContext context = gridContext();
		return context == null ? null : context.toWorld(eyeLocal());
	}

	/** Avant de la caméra dans le monde (vecteur unité), ou null sans grille. */
	public @Nullable Vec3 forwardWorld() {
		GridContext context = gridContext();
		return context == null ? null : context.toWorldDir(CameraBlock.forwardLocal(orientation())).normalize();
	}

	// --- Verrou -----------------------------------------------------------------------------------------

	/** Verrou noté sur la caméra, sans contrôle (null : aucun). */
	public @Nullable TargetLock rawLock() {
		return lock;
	}

	/**
	 * Verrou de la caméra s'il vaut encore au tick {@code gameTime} ({@link TargetLock#check} depuis son œil), sinon null : un verrou
	 * qui ne vaut plus est oublié ; un verrou en attente (vaisseau dans un chunk non chargé : revue du lot 6, M-11) est gardé.
	 */
	public @Nullable TargetLock lock(ServerLevel serverLevel, long gameTime) {
		if (lock == null) {
			return null;
		}
		Vec3 eye = eyeWorld();
		TargetLock.Status status = eye == null ? TargetLock.Status.LOST : lock.check(serverLevel, eye, gameTime);
		if (!status.kept()) {
			setLock(null);
			return null;
		}
		return status.valid() ? lock : null;
	}

	public void setLock(@Nullable TargetLock newLock) {
		if (lock != newLock) {
			lock = newLock;
			markChangedWithoutTicket();
		}
	}

	/** {@code scan} et {@code lock} refusées maintenant (lot 8, {@link CameraActions#refuses}) ; sans effet de bord. */
	@Override
	public boolean refuses(String actionId) {
		return CameraActions.refuses(this, actionId, null);
	}

	/** Comme {@link #refuses(String)}, dans la part du plafond des balayages de l'auteur {@code agent} (revue du lot 8, I-1). */
	@Override
	public boolean refuses(String actionId, Agent agent) {
		return CameraActions.refuses(this, actionId, agent);
	}

	// --- Persistance ------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		charge = new ScanCharge(input.getDoubleOr(CHARGE_KEY, 0.0));
		lastScan = input.read(LAST_SCAN_KEY, ScanResult.CODEC).orElse(ScanResult.NONE);
		lock = input.read(LOCK_KEY, TargetLock.CODEC).orElse(null);
		Optional<Boolean> powered = input.read(LAST_POWERED_KEY, Codec.BOOL);
		lastPowered = powered.orElse(false);
		lastPoweredKnown = powered.isPresent();
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (charge.value() > 0.0) {
			output.putDouble(CHARGE_KEY, charge.value());
		}
		if (lastScan.tick() >= 0L) {
			output.store(LAST_SCAN_KEY, ScanResult.CODEC, lastScan);
		}
		if (lock != null) {
			output.store(LOCK_KEY, TargetLock.CODEC, lock);
		}
		// Toujours écrit (revue du lot 7) : absent, il est inconnu (sauvegarde d'avant le lot 6B).
		if (lastPoweredKnown) {
			output.putBoolean(LAST_POWERED_KEY, lastPowered);
		}
	}

	// --- Écran -----------------------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return ConfigSchema.EMPTY;
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return false;
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return null;
	}

	/**
	 * Charge (m, arrondie) et plafond ; dernier balayage : genre, distance, longueur balayée, âge (s), arrêt en zone non chargée ;
	 * verrou noté sur la caméra et ses secondes restantes.
	 */
	@Override
	public CompoundTag screenState() {
		CompoundTag state = new CompoundTag();
		state.putInt(SCREEN_CHARGE, (int) Math.floor(scanCharge()));
		state.putInt(SCREEN_MAX, (int) CameraSettings.maxScanRange());
		long now = level == null ? 0L : level.getGameTime();
		if (lastScan.tick() >= 0L) {
			state.putInt(SCREEN_KIND, lastScan.kind().code());
			state.putDouble(SCREEN_DISTANCE, Math.rint(lastScan.distance() * 10.0) / 10.0);
			state.putInt(SCREEN_RANGE, (int) Math.round(lastScan.range()));
			state.putInt(SCREEN_AGE, (int) Math.max(0L, (now - lastScan.tick()) / 20L));
			state.putBoolean(SCREEN_UNLOADED, lastScan.unloaded());
		}
		TargetLock current = level instanceof ServerLevel serverLevel ? lock(serverLevel, now) : lock;
		state.putBoolean(SCREEN_LOCKED, current != null);
		if (current != null) {
			state.putInt(SCREEN_LOCK_LEFT, (int) (current.ticksLeft(now) / 20L));
		}
		return state;
	}

	@Override
	public Component getDisplayName() {
		return terminalName();
	}

	@Override
	public @Nullable AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new BlockConfigMenu(ModMenus.CAMERA, containerId, inventory, this);
	}
}
