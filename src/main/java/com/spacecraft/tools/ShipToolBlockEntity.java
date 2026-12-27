package com.spacecraft.tools;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.content.item.DrillEffects;
import com.spacecraft.content.item.DrillRules;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConveyorComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.Equippable;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.registry.ModBlockEntities;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Outil de vaisseau (P9_DESIGN §7.1) : foreuse, soudeuse ou meuleuse selon le bloc ({@link ShipToolKind}), dans le monde ou
 * à bord, avec le même code (règle R1 : tout passe par le {@link GridContext}).
 * <ul>
 *   <li>{@link #isActive} = fonctionnel, en marche ({@link #isWorking}) et utilisé : marche continue ({@link #isContinuous},
 *       action {@code use_toggle}, réglage de l'écran) ou gâchette tenue ({@link #setTriggerHeld} : bloc {@link Equippable},
 *       emplacement {@code equip} de la barre d'outils du poste, clic gauche tenu par le pilote) ;</li>
 *   <li>énergie : {@code activeMW} demandés tant qu'il est actif (priorité {@link PowerPriority#UTILITY}) ; le débit du
 *       tick est proportionnel à la satisfaction reçue (rationné à 0,5 : mi-vitesse) ;</li>
 *   <li>composants et butin passent par le réseau de convoyeurs de sa grille et un tampon interne de 9 emplacements
 *       ({@link ConveyorComponentSource}) : réseau plein, l'outil s'arrête ({@link ShipToolStatus#CARGO_FULL}), rien n'est
 *       lâché au sol. Le tampon est sauvegardé ; il n'est accessible ni aux entonnoirs ni aux tubes (aucune face) et son
 *       contenu suit le bloc quand on le meule (comme un conteneur) ;</li>
 *   <li>protections : le faux joueur du propriétaire ({@code GridAgent}) est présenté aux mods de protection ; les refus de
 *       la foreuse sont mémorisés par cible tant que l'outil reste actif, les accords de la meuleuse et de la soudeuse
 *       {@value #APPROVAL_TICKS} ticks au plus (revue finale) ; sans propriétaire sur un serveur multijoueur, l'outil ne
 *       travaille pas hors de sa grille ({@link ShipToolStatus#NO_OWNER}) ;</li>
 *   <li>expérience des minerais forés (2026-10-28) : au pilote aux commandes du vaisseau, sinon en orbes regroupées à la tête
 *       ({@link ShipDrill#payExperience}) ; transitoire.</li>
 * </ul>
 * Travail du tick : {@link ShipDrill}, {@link ShipWelder}, {@link ShipGrinder}. État détaillé ({@link StatusDetail}) : écran
 * générique et terminal de grille. Sauvegardé : marche continue ({@code continuous}) et tampon ({@code Items}).
 */
public class ShipToolBlockEntity extends SEBlockEntity implements PowerConsumer, WorldlyContainer, Configurable, Equippable, StatusDetail {
	public static final int BUFFER_SIZE = 9;
	public static final String CONTINUOUS_KEY = "continuous";
	/** Réglage de l'écran générique : marche continue (comme l'action {@code use_toggle}). */
	public static final int FIELD_CONTINUOUS = ConfigSchema.FIRST_BLOCK_FIELD;
	private static final ConfigSchema SCHEMA = ConfigSchema.of(ConfigField.bool(FIELD_CONTINUOUS, "gui.spacecraft.ship_tool.continuous"));
	/** La gâchette doit être réaffirmée à chaque tick (barre d'outils) : elle retombe d'elle-même après ce délai. */
	static final long TRIGGER_TICKS = 2;
	/** Outil arrêté avec un reste dans son tampon : nouvel essai de rangement toutes les 20 ticks. */
	private static final int IDLE_FLUSH_TICKS = 20;
	/** Durée de vie d'un accord des protections pour une cible (ticks). */
	static final int APPROVAL_TICKS = 20;
	private static final int[] NO_SLOTS = new int[0];

	/** Cible d'une soudeuse ou d'une meuleuse : vaisseau (null : monde) et position de grille. */
	record TargetKey(@Nullable UUID ship, long pos) {
	}

	private NonNullList<ItemStack> buffer = NonNullList.withSize(BUFFER_SIZE, ItemStack.EMPTY);
	private boolean continuous;
	private long triggerTick = Long.MIN_VALUE;
	private final SuppliedPower supplied = new SuppliedPower();
	private ShipToolStatus status = ShipToolStatus.OFF;
	private @Nullable Item missing;
	private boolean sessionOpen;
	private final int effectPhase;
	// Session d'utilisation (oubliée quand l'outil s'arrête) : avancement de la foreuse, refus et accords des protections.
	final DrillProgress drillProgress = new DrillProgress();
	/** Fissure du bloc que la foreuse entame (identifiant stable par foreuse), effacée quand elle ne fore plus. */
	final DrillEffects.Crack drillCrack = new DrillEffects.Crack();
	/** Bloc entamé réservé contre les foreuses voisines ({@link DrillClaims}) et son niveau, ou null ; transitoire. */
	@Nullable BlockPos claimed;
	@Nullable ServerLevel claimedLevel;
	/**
	 * Foreuse : état de chaque case candidate au balayage du tick (position → état), pour ne pas relire la règle à la casse d'un bloc
	 * resté le même ({@link ShipDrill#work}) ; transitoire, vidé à chaque tick.
	 */
	final Long2ObjectOpenHashMap<BlockState> drillScan = new Long2ObjectOpenHashMap<>();
	/** Foreuse : voisinage chargé des cases, par chunk, remis à zéro à chaque tick ({@link DrillRules.LoadedArea}) ; transitoire. */
	final DrillRules.LoadedArea drillArea = new DrillRules.LoadedArea();
	/**
	 * Foreuse arrêtée par un cargo plein sur un bloc abattu : ce bloc, son état et le tick du prochain essai
	 * ({@link ShipToolSettings#drillCargoRetryInterval}) ; transitoire.
	 */
	@Nullable BlockPos drillHeldPos;
	@Nullable BlockState drillHeldState;
	long drillRetryTick;
	private final Set<BlockPos> refused = new HashSet<>();
	/** Accords des protections : (tick << 1) | permis, valables {@value #APPROVAL_TICKS} ticks. */
	private final Map<TargetKey, Long> approvals = new HashMap<>();
	/** Case projetée refusée (place prise, tête refusée) : tick du prochain essai, et raison à montrer jusque-là. */
	private record Refusal(long retry, ShipToolStatus reason) {
	}

	/** Soudeuse : cases projetées refusées, réessayées après {@link ShipToolSettings#obstructedRetryInterval} ticks. */
	private final Map<TargetKey, Refusal> refusals = new HashMap<>();
	/** Soudeuse : première case de partie mobile restée sans examen, faute de budget ({@link ShipToolSettings#maxObstructed}), ou null. */
	@Nullable TargetKey resume;
	private @Nullable FakePlayer agent;
	private String agentGridName = "";
	/**
	 * Foreuse : expérience des blocs cassés pas encore remise (points, transitoire) ; payée au pilote à chaque tick, sinon en
	 * orbes regroupées au plus une fois par seconde et à l'arrêt ({@link ShipDrill#payExperience}).
	 */
	int pendingExperience;

	public ShipToolBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.SHIP_TOOL, pos, state);
		this.effectPhase = Math.floorMod(Long.hashCode(pos.asLong()), 64);
	}

	public ShipToolKind kind() {
		return getBlockState().getBlock() instanceof ShipToolHolder tool ? tool.kind() : ShipToolKind.DRILL;
	}

	/** Face de travail, en coordonnées de grille. */
	public Direction facing() {
		return SEBlock.facing(getBlockState());
	}

	// --- Utilisation -----------------------------------------------------------------------------------------

	public boolean isContinuous() {
		return continuous;
	}

	/** Marche continue (action {@code use_toggle}, écran) ; vrai si elle a changé. */
	public boolean setContinuous(boolean continuous) {
		if (this.continuous == continuous) {
			return false;
		}
		this.continuous = continuous;
		setChanged();
		return true;
	}

	/**
	 * Gâchette du poste (D9 : emplacement « équiper » de la barre d'outils, clic gauche tenu par le pilote ; réaffirmée à
	 * chaque tick du vaisseau par {@code EquipService} tant qu'elle est tenue). Transitoire : elle retombe
	 * {@value #TRIGGER_TICKS} ticks après la dernière réaffirmation, sans rien sauvegarder.
	 */
	@Override
	public void setTriggerHeld(boolean held) {
		triggerTick = held && level != null ? level.getGameTime() : Long.MIN_VALUE;
	}

	public boolean triggerHeld() {
		return level != null && triggerTick != Long.MIN_VALUE && level.getGameTime() - triggerTick <= TRIGGER_TICKS;
	}

	/** Fonctionnel, en marche, et utilisé (marche continue ou gâchette tenue). */
	public boolean isActive() {
		return isWorking() && (continuous || triggerHeld());
	}

	/** État du dernier tick (transitoire). */
	public ShipToolStatus status() {
		return status;
	}

	/** Soudeuse : composant qui manquait au dernier tick, ou null. */
	public @Nullable Item missing() {
		return missing;
	}

	/** Satisfaction électrique reçue à la dernière résolution du réseau (valable ce tick et le suivant). */
	public double satisfaction() {
		return level != null ? supplied.get(level.getGameTime()) : 0.0;
	}

	// --- Tick ------------------------------------------------------------------------------------------------

	@Override
	public void serverTick(GridContext context) {
		if (!(context.level() instanceof ServerLevel level)) {
			return;
		}
		boolean active = isActive();
		if (!active) {
			if (sessionOpen) {
				// Expérience retenue d'une foreuse sans pilote : lâchée à l'arrêt, rien ne se perd.
				ShipDrill.payExperience(this, context, level, true);
				endSession();
			}
			status = isWorking() ? ShipToolStatus.IDLE : ShipToolStatus.OFF;
			missing = null;
			// Reste du tampon (réseau plein à l'arrêt) : rangé dès que la place revient, même outil arrêté.
			if (isFunctional() && !isEmpty() && Math.floorMod(level.getGameTime() + effectPhase, IDLE_FLUSH_TICKS) == 0) {
				source(context).flush();
			}
			return;
		}
		sessionOpen = true;
		ConveyorComponentSource source = source(context);
		if (!isEmpty()) {
			source.flush();
		}
		double power = satisfaction();
		if (!(power > 0.0)) {
			status = ShipToolStatus.NO_POWER;
			drillCrack.clear();
			return;
		}
		missing = null;
		if (kind() != ShipToolKind.WELDER && !GridAgent.mayWorkOutside(context, this)) {
			// Foreuse et meuleuse ne travaillent que hors de leur grille : sans propriétaire (multijoueur), rien (revue finale, I4).
			status = ShipToolStatus.NO_OWNER;
			drillCrack.clear();
			return;
		}
		status = switch (kind()) {
			case DRILL -> ShipDrill.work(this, context, source, power);
			case WELDER -> ShipWelder.work(this, context, source, power);
			case GRINDER -> ShipGrinder.work(this, context, source, power);
		};
		if (pendingExperience > 0) {
			ShipDrill.payExperience(this, context, level, false);
		}
	}

	/**
	 * Source de composants du tick : réseau de convoyeurs de la grille à ce bloc (avec les grilles reliées par connecteur),
	 * tampon de l'outil ; le filet de sécurité lâche au bloc ce qui n'entrerait nulle part (n'arrive pas, voir
	 * {@link ConveyorComponentSource}).
	 */
	ConveyorComponentSource source(GridContext context) {
		ConveyorNetwork network = context.grid().conveyorNetwork(gridPos());
		return new ConveyorComponentSource(this, network, stack -> context.dropOrGive(gridPos(), stack, null));
	}

	/**
	 * Faux joueur du propriétaire ({@link GridAgent#of}), placé au centre du bloc. Fabric ne le garde que par référence
	 * faible : un ramasse-miettes peut le libérer et l'appel suivant reconstruit un {@code ServerPlayer} (lourd). L'outil le
	 * garde donc pendant sa session d'utilisation (il tient déjà son niveau) et le relâche à l'arrêt ou au retrait ; il est
	 * redemandé si le propriétaire, le nom de la grille ou le niveau changent (seule exception à la règle « pas au-delà du
	 * tick » de {@link GridAgent}).
	 */
	FakePlayer agent(GridContext context) {
		UUID owner = GridOwners.ownerOf(context, this);
		String gridName = GridOwners.gridName(context);
		FakePlayer current = agent;
		if (current == null || current.level() != context.level() || !current.getUUID().equals(owner != null ? owner : FakePlayer.DEFAULT_UUID)
			|| !gridName.equals(agentGridName)) {
			current = GridAgent.of(context, this);
			agent = current;
			agentGridName = gridName;
		} else {
			Vec3 at = context.toWorld(Vec3.atCenterOf(gridPos()));
			current.setPos(at.x, at.y, at.z);
		}
		return current;
	}

	/**
	 * Fin d'utilisation : avancement (sa fissure et sa réservation), refus et accords oubliés (redemandés à la prochaine mise en
	 * route), agent relâché.
	 */
	private void endSession() {
		sessionOpen = false;
		drillProgress.reset();
		drillCrack.clear();
		DrillClaims.release(this);
		drillScan.clear();
		drillHeldPos = null;
		drillHeldState = null;
		refused.clear();
		approvals.clear();
		refusals.clear();
		resume = null;
		agent = null;
	}

	@Override
	public void setRemoved() {
		super.setRemoved();
		agent = null;
		drillCrack.clear();
		DrillClaims.release(this);
	}

	/** Fissure de la foreuse (bloc et étape affichés) ; tests. */
	public DrillEffects.Crack drillCrack() {
		return drillCrack;
	}

	void setMissing(@Nullable Item missing) {
		this.missing = missing;
	}

	/** Vrai un tick sur {@link ShipToolSettings#effectInterval} (décalé par bloc) : particules et sons. */
	boolean effectTick() {
		return level != null && Math.floorMod(level.getGameTime() + effectPhase, Math.max(1, ShipToolSettings.effectInterval)) == 0;
	}

	/** Expérience retenue par la foreuse, pas encore remise (points ; tests). */
	public int pendingExperience() {
		return pendingExperience;
	}

	/** Vrai un tick sur {@code interval} (décalé par bloc, comme {@link #effectTick}) : orbes d'expérience regroupées. */
	boolean experienceTick(int interval) {
		return level != null && Math.floorMod(level.getGameTime() + effectPhase, Math.max(1, interval)) == 0;
	}

	boolean isRefused(BlockPos worldPos) {
		return refused.contains(worldPos);
	}

	void refuse(BlockPos worldPos) {
		if (refused.size() >= ShipToolSettings.maxRememberedTargets) {
			refused.clear();
		}
		refused.add(worldPos.immutable());
	}

	/**
	 * Accord des protections mémorisé pour cette cible, ou null s'il n'y en a pas ou s'il a plus de
	 * {@value #APPROVAL_TICKS} ticks (revue finale : une protection posée ou un propriétaire changé pendant que l'outil reste
	 * actif est revu au plus tard une seconde après).
	 */
	@Nullable Boolean approval(TargetKey key) {
		Long stamp = approvals.get(key);
		if (stamp == null || level == null) {
			return null;
		}
		long now = level.getGameTime();
		long at = stamp >> 1;
		if (now - at >= APPROVAL_TICKS || now < at) {
			approvals.remove(key);
			return null;
		}
		return (stamp & 1L) != 0L;
	}

	void approve(TargetKey key, boolean allowed) {
		if (approvals.size() >= ShipToolSettings.maxRememberedTargets) {
			approvals.clear();
		}
		long now = level == null ? 0L : level.getGameTime();
		approvals.put(key, (now << 1) | (allowed ? 1L : 0L));
	}

	/** Raison pour laquelle cette case vient d'être refusée, à ne pas réessayer encore ; null : à essayer. */
	@Nullable ShipToolStatus refusal(TargetKey key) {
		Refusal refusal = refusals.get(key);
		if (refusal == null || level == null) {
			return null;
		}
		long wait = refusal.retry() - level.getGameTime();
		if (wait <= 0 || wait > ShipToolSettings.obstructedRetryInterval) {
			refusals.remove(key);
			return null;
		}
		return refusal.reason();
	}

	void refuse(TargetKey key, ShipToolStatus reason) {
		if (refusals.size() >= ShipToolSettings.maxRememberedTargets) {
			refusals.clear();
		}
		refusals.put(key, new Refusal((level == null ? 0L : level.getGameTime()) + ShipToolSettings.obstructedRetryInterval, reason));
	}

	// --- Énergie ----------------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	/** {@code activeMW} tant que l'outil est actif (qu'il trouve ou non de quoi travailler), sinon rien. */
	@Override
	public double demand() {
		return isActive() ? kind().definition().activeMW() : 0.0;
	}

	@Override
	public double maxDemand() {
		return kind().definition().activeMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(satisfaction, level.getGameTime());
		}
	}

	// --- Configuration (écran générique, P9 lot S) -------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return SCHEMA;
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return fieldId == FIELD_CONTINUOUS && value instanceof ConfigValue.Bool bool && setContinuous(bool.value());
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return fieldId == FIELD_CONTINUOUS ? new ConfigValue.Bool(continuous) : null;
	}

	/**
	 * État détaillé affiché sous le titre de l'écran générique (« Cargo plein », « Manque : Moteur »…), relu toutes les
	 * 10 ticks par le menu ({@link BlockConfigService#STATUS}).
	 */
	@Override
	public CompoundTag screenState() {
		Status detail = statusDetail();
		CompoundTag tag = new CompoundTag();
		tag.putString(BlockConfigService.STATUS, detail.key());
		if (!detail.argument().isEmpty()) {
			tag.putString(BlockConfigService.STATUS_ARG, detail.argument());
		}
		if (detail.bad()) {
			tag.putBoolean(BlockConfigService.STATUS_BAD, true);
		}
		return tag;
	}

	/** État du dernier tick, objet manquant compris (écran générique, terminal de grille). */
	@Override
	public Status statusDetail() {
		String argument = missing != null && status == ShipToolStatus.MISSING ? missing.getDescriptionId() : "";
		return new Status(status.translationKey(), argument, status.blocked());
	}

	// --- Tampon (conteneur sans face) -------------------------------------------------------------------------

	@Override
	public int getContainerSize() {
		return BUFFER_SIZE;
	}

	@Override
	public boolean isEmpty() {
		for (ItemStack stack : buffer) {
			if (!stack.isEmpty()) {
				return false;
			}
		}
		return true;
	}

	@Override
	public ItemStack getItem(int slot) {
		return buffer.get(slot);
	}

	@Override
	public ItemStack removeItem(int slot, int count) {
		ItemStack removed = ContainerHelper.removeItem(buffer, slot, count);
		if (!removed.isEmpty()) {
			setChanged();
		}
		return removed;
	}

	@Override
	public ItemStack removeItemNoUpdate(int slot) {
		return ContainerHelper.takeItem(buffer, slot);
	}

	@Override
	public void setItem(int slot, ItemStack stack) {
		// Un raccourci de construction n'entre dans aucun conteneur : il est supprimé (ConstructionShortcuts#admit).
		stack = ConstructionShortcuts.admit(stack);
		buffer.set(slot, stack);
		stack.limitSize(getMaxStackSize(stack));
		setChanged();
	}

	@Override
	public void clearContent() {
		buffer.clear();
	}

	@Override
	public int[] getSlotsForFace(Direction direction) {
		return NO_SLOTS;
	}

	@Override
	public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction direction) {
		return false;
	}

	@Override
	public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction direction) {
		return false;
	}

	// --- NBT ----------------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		continuous = input.getBooleanOr(CONTINUOUS_KEY, false);
		buffer = NonNullList.withSize(BUFFER_SIZE, ItemStack.EMPTY);
		ContainerHelper.loadAllItems(input, buffer);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (continuous) {
			output.putBoolean(CONTINUOUS_KEY, true);
		}
		ContainerHelper.saveAllItems(output, buffer, false);
	}
}
